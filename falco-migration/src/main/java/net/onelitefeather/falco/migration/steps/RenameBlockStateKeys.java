package net.onelitefeather.falco.migration.steps;

import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.onelitefeather.falco.migration.MigrationContext;
import net.onelitefeather.falco.migration.MigrationStep;
import org.jetbrains.annotations.ApiStatus;

/**
 * Renames the keys of a block palette entry from {@code Name} and {@code Properties} to {@code id}
 * and {@code properties}, which is what the game reads since {@code DataVersion} 5006, the
 * development of Minecraft 26.3.
 * <p>
 * The version is the one the game's own {@code BlockStateFieldNamesFix} is registered for, read from
 * the official 26.3 server on 2026-12-24. The game does not refuse an entry it finds no {@code id}
 * in. It puts air in its place, so a chunk which carries a new version and the old keys loses every
 * block it holds.
 * </p>
 * <p>
 * <b>The version of the chunk does not decide whether this step runs, only the keys do.</b> Falco up
 * to 3.0.4 wrote the old keys whatever version it stamped, so such chunks exist and are repaired
 * here. An entry the game wrote as a bare name has neither key and is left alone.
 * </p>
 * <p>
 * This step has to run after {@link TranslateBlockStates}, which works on the old keys.
 * </p>
 *
 * @since 3.0.5
 */
@ApiStatus.Experimental
public final class RenameBlockStateKeys implements MigrationStep {

    private static final int RENAMED_SINCE = 5006;

    private static final String SECTIONS_KEY = "sections";
    private static final String BLOCK_STATES_KEY = "block_states";
    private static final String PALETTE_KEY = "palette";

    /**
     * Creates a new instance of this stateless step.
     */
    public RenameBlockStateKeys() {
    }

    @Override
    public boolean appliesTo(int sourceVersion) {
        return true;
    }

    @Override
    public CompoundBinaryTag apply(CompoundBinaryTag chunk, MigrationContext context) {
        if (context.targetVersion() < RENAMED_SINCE || !(chunk.get(SECTIONS_KEY) instanceof ListBinaryTag sections)) {
            return chunk;
        }

        ListBinaryTag.Builder<BinaryTag> renamed = ListBinaryTag.builder();

        for (BinaryTag section : sections) {
            renamed.add(section instanceof CompoundBinaryTag compound ? renameSection(compound) : section);
        }
        return chunk.put(SECTIONS_KEY, renamed.build());
    }

    private static CompoundBinaryTag renameSection(CompoundBinaryTag section) {
        if (!(section.get(BLOCK_STATES_KEY) instanceof CompoundBinaryTag states)
                || !(states.get(PALETTE_KEY) instanceof ListBinaryTag palette)) {
            return section;
        }

        ListBinaryTag.Builder<BinaryTag> renamed = ListBinaryTag.builder();

        for (BinaryTag entry : palette) {
            renamed.add(entry instanceof CompoundBinaryTag compound
                    ? rename(rename(compound, "Name", "id"), "Properties", "properties")
                    : entry);
        }
        return section.put(BLOCK_STATES_KEY, states.put(PALETTE_KEY, renamed.build()));
    }

    private static CompoundBinaryTag rename(CompoundBinaryTag entry, String oldKey, String newKey) {
        BinaryTag value = entry.get(oldKey);
        return value == null ? entry : entry.remove(oldKey).put(newKey, value);
    }
}
