package com.solarbiscuit.atmosphera.torrente.water;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.solarbiscuit.atmosphera.lib.state.ChunkRebuilds;
import com.solarbiscuit.atmosphera.lib.util.AtmosJson;
import com.solarbiscuit.atmosphera.torrente.Torrente;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.tags.TagKey;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 0.9.0 "Puddles": the block states whose top face can hold a puddle, as a table indexed by block-state id that the
 * mesh threads read ({@link #holds}; published through a volatile field).
 * <p>
 * 0.11.2: the table starts with the files' entries only; every other state is worked out when a mesh thread first asks for
 * it ({@link Known}). Testing all states up front made ModernFix build the block-state cache of each one, which it leaves
 * until needed: 25 s of the launch and 25 s of joining a world in a pack with 2 million states.
 * <p>
 * Rule: a full opaque cube ({@code isSolidRender}) without a fluid, plus the {@code surfaces} entries, minus the
 * {@code never} entries. The entries come from {@code assets/<namespace>/puddles/*.json} of the mods and resource
 * packs, lowest pack first; a copy with {@code "replace": true} drops the lower copies of the same file:
 * <pre>{@code
 * { "replace": false,
 *   "surfaces": ["minecraft:dirt_path"],                       // not full cubes, but they hold puddles
 *   "never":    ["minecraft:sand", "#minecraft:ice", "somemod:*"] }
 * }</pre>
 * Entries are a block id, {@code namespace:*} or {@code #namespace:tag}. Assets rather than data tags: a server without
 * Torrente sends its own tags, which would drop ours. A server's tags are bound only once it has sent them, so the table is
 * built again on Forge's {@code TagsUpdatedEvent} ({@link #onTagsUpdated}); a changed table remeshes the loaded chunks.
 * In singleplayer they are bound at login already ({@link #onLogin}).
 * Whether rain reaches a face (roofs, trees, a carpet on top) is decided per pixel from the column field's rain top.
 * <p>
 * Same approach as Gale's {@code WavingLoader}, with a smaller entry syntax (no block-state properties); a candidate for
 * a shared parser in the family audit "Concordance".
 */
public final class PuddleTable extends SimplePreparableReloadListener<PuddleTable.Lists> {
    /** The entries of every file, in pack order (later entries win). */
    record Lists(List<String> surfaces, List<String> never, int files) {
    }

    private static volatile Known table = new Known(new byte[0]);
    private static volatile Lists lists = new Lists(List.of(), List.of(), 0);

    /** Mesh threads: whether this state's top face may hold a puddle. One array read after the first time; no allocation. */
    static boolean holds(BlockState state) {
        return table.holds(Block.getId(state), state, PuddleTable::byRule);
    }

    /** The rule for a state that no file names: a full opaque cube without a fluid. */
    private static boolean byRule(BlockState state) {
        try {
            return state.getFluidState().isEmpty() && state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        } catch (RuntimeException e) {
            return false; // a mod block that needs a real level: no puddles on it
        }
    }

    /**
     * What is known per state id: the files' entries from the start, the rest once it was asked for. Mesh threads may work
     * out the same state at once: they store the same answer. No game classes in here, so that it can be tested.
     */
    static final class Known {
        static final byte UNKNOWN = 0;
        static final byte NO = 1;
        static final byte YES = 2;

        /** As built from the files, never written again: what a later build is compared with. */
        private final byte[] entries;
        private final byte[] states;

        Known(byte[] entries) {
            this.entries = entries;
            this.states = entries.clone();
        }

        /** Id 0 is also what an unregistered state gets, and an id past the end came later: both are not stored. */
        <T> boolean holds(int id, T state, Predicate<T> rule) {
            if (id <= 0 || id >= states.length) {
                return rule.test(state);
            }
            byte known = states[id];
            if (known == UNKNOWN) {
                known = rule.test(state) ? YES : NO;
                states[id] = known;
            }
            return known == YES;
        }

        boolean sameEntries(byte[] other) {
            return Arrays.equals(entries, other);
        }

        boolean isEmpty() {
            return entries.length == 0;
        }
    }

    @Override
    protected Lists prepare(ResourceManager manager, ProfilerFiller profiler) {
        List<String> surfaces = new ArrayList<>();
        List<String> never = new ArrayList<>();
        int files = 0;
        for (Map.Entry<ResourceLocation, List<Resource>> file
                : manager.listResourceStacks("puddles", path -> path.getPath().endsWith(".json")).entrySet()) {
            List<String> fileSurfaces = new ArrayList<>();
            List<String> fileNever = new ArrayList<>();
            for (Resource resource : file.getValue()) {
                try {
                    int ignored = merge(AtmosJson.read(resource), fileSurfaces, fileNever);
                    if (ignored > 0) {
                        Torrente.LOGGER.warn("Puddles: ignored {} value(s) of the wrong kind in {} from {}", ignored,
                                file.getKey(), resource.sourcePackId());
                    }
                } catch (IOException | RuntimeException e) { // a broken file of one pack: the others still count
                    Torrente.LOGGER.warn("Puddles: could not read {} from {}: {}", file.getKey(), resource.sourcePackId(),
                            e.toString());
                }
            }
            surfaces.addAll(fileSurfaces);
            never.addAll(fileNever);
            files++;
        }
        return new Lists(List.copyOf(surfaces), List.copyOf(never), files);
    }

    /**
     * Adds one file's entries to the lists of the copies below it ({@code "replace": true} empties them first). Returns how
     * many values were of the wrong kind and left out (0.10.0: only {@code true} replaces, and entries are strings).
     */
    static int merge(JsonObject json, List<String> surfaces, List<String> never) {
        int ignored = 0;
        JsonElement replace = json.get("replace");
        if (replace instanceof JsonPrimitive p && p.isBoolean()) {
            if (p.getAsBoolean()) {
                surfaces.clear();
                never.clear();
            }
        } else if (replace != null) {
            ignored++;
        }
        return ignored + read(json, "surfaces", surfaces) + read(json, "never", never);
    }

    private static int read(JsonObject json, String key, List<String> out) {
        JsonElement e = json.get(key);
        if (!(e instanceof JsonArray a)) {
            return e == null ? 0 : 1;
        }
        int ignored = 0;
        for (JsonElement entry : a) {
            if (entry instanceof JsonPrimitive p && p.isString()) {
                out.add(p.getAsString().trim());
            } else {
                ignored++;
            }
        }
        return ignored;
    }

    @Override
    protected void apply(Lists loaded, ResourceManager manager, ProfilerFiller profiler) {
        lists = loaded;
        rebuild("resource reload");
    }

    /** Render thread, on {@code TagsUpdatedEvent} from the server's packet: the {@code #tag} entries resolve now. */
    public static void onTagsUpdated() {
        rebuild("tags");
    }

    /**
     * 0.11.6: render thread, at login, before the first chunk: Forge may have assigned the block-state ids anew, and in
     * singleplayer the tags are bound already, so that the tag packet changes nothing any more.
     */
    public static void onLogin() {
        rebuild("login");
    }

    private static void rebuild(String when) {
        Lists l = lists;
        byte[] next = new byte[Block.BLOCK_STATE_REGISTRY.size()];
        for (String entry : l.surfaces()) {
            apply(next, entry, Known.YES);
        }
        for (String entry : l.never()) {
            apply(next, entry, Known.NO);
        }
        Known previous = table;
        if (previous.sameEntries(next)) {
            return; // the rule does not depend on tags or packs: what was worked out so far stays right
        }
        table = new Known(next);
        int count = 0;
        for (byte b : next) {
            count += b == Known.UNKNOWN ? 0 : 1;
        }
        Torrente.LOGGER.info("Puddle table ready ({}): {} of {} block states named by {} file(s), the rest on first use.", when,
                count, next.length, l.files());
        // Chunks meshed with the old table keep its bits until rebuilt. 0.11.6: the lib makes one rebuild of all requests.
        // 0.11.8 (T-19): only while puddles run; switching them on rebuilds the chunks anyway (the light bits).
        if (!previous.isEmpty() && Puddles.running()) {
            ChunkRebuilds.request("puddles (" + when + ")");
        }
    }

    /** One entry: a block id, {@code namespace:*} or {@code #namespace:tag}. Unknown blocks and unbound tags are skipped. */
    private static void apply(byte[] t, String entry, byte value) {
        if (entry.startsWith("#")) {
            ResourceLocation tag = ResourceLocation.tryParse(entry.substring(1));
            if (tag != null) {
                for (Holder<Block> holder : BuiltInRegistries.BLOCK.getTagOrEmpty(TagKey.create(Registries.BLOCK, tag))) {
                    set(t, holder.value(), value);
                }
            }
            return;
        }
        if (entry.endsWith(":*")) {
            String namespace = entry.substring(0, entry.length() - 2);
            for (Block block : BuiltInRegistries.BLOCK) {
                if (BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals(namespace)) {
                    set(t, block, value);
                }
            }
            return;
        }
        ResourceLocation id = ResourceLocation.tryParse(entry);
        if (id != null) {
            BuiltInRegistries.BLOCK.getOptional(id).ifPresent(block -> set(t, block, value));
        }
    }

    private static void set(byte[] t, Block block, byte value) {
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            int id = Block.getId(state);
            if (id >= 0 && id < t.length) {
                t[id] = value;
            }
        }
    }
}
