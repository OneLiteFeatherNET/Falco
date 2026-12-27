package net.onelitefeather.falco.migration.steps;

import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import net.onelitefeather.falco.migration.ChunkMigration;
import net.onelitefeather.falco.migration.MigrationContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Pins {@link RenameBlockStateKeys} to the version at which the game renamed the keys of a block
 * palette entry, and makes sure the chain leaves a palette in the new form alone.
 */
class RenameBlockStateKeysTest {

    private static final CompoundBinaryTag PROPERTIES = CompoundBinaryTag.builder().putString("axis", "x").build();
    private static final CompoundBinaryTag OLD = CompoundBinaryTag.builder()
            .putString("Name", "minecraft:oak_log").put("Properties", PROPERTIES).build();
    private static final CompoundBinaryTag NEW = CompoundBinaryTag.builder()
            .putString("id", "minecraft:oak_log").put("properties", PROPERTIES).build();

    private static CompoundBinaryTag chunk(int dataVersion, BinaryTag... palette) {
        CompoundBinaryTag states = CompoundBinaryTag.builder()
                .put("palette", ListBinaryTag.from(List.of(palette)))
                .build();
        return CompoundBinaryTag.builder()
                .putInt("DataVersion", dataVersion)
                .put("sections", ListBinaryTag.from(List.of(CompoundBinaryTag.builder()
                        .putByte("Y", (byte) 0)
                        .put("block_states", palette.length == 1 ? states : states.putLongArray("data", new long[256]))
                        .build())))
                .build();
    }

    private static ListBinaryTag palette(CompoundBinaryTag chunk) {
        return chunk.getList("sections", BinaryTagTypes.COMPOUND).getCompound(0)
                .getCompound("block_states").getList("palette");
    }

    @Test
    void testTheKeysAreRenamedForATargetWhichReadsTheNewOnes() {
        assertEquals(NEW, palette(new RenameBlockStateKeys()
                .apply(chunk(3700, OLD), new MigrationContext(3700, 5006))).getCompound(0));
    }

    @Test
    void testTheKeysAreKeptForATargetWhichReadsTheOldOnes() {
        CompoundBinaryTag chunk = chunk(3700, OLD);

        assertSame(chunk, new RenameBlockStateKeys().apply(chunk, new MigrationContext(3700, 5005)));
    }

    @Test
    void testAChunkWithOldKeysUnderANewVersionIsRepaired() {
        // Falco up to 3.0.4 stamped chunks with the version of Minecraft 26.3 and wrote the old keys.
        assertEquals(NEW, palette(ChunkMigration.migrate(chunk(5023, OLD), 5141)).getCompound(0));
    }

    @Test
    void testTheChainLeavesAPaletteOfTheCurrentGameAlone() {
        CompoundBinaryTag bare = CompoundBinaryTag.builder().putString("", "minecraft:stone").build();
        CompoundBinaryTag mixed = chunk(5023, bare, NEW);
        CompoundBinaryTag names = chunk(5023, StringBinaryTag.stringBinaryTag("minecraft:stone"),
                StringBinaryTag.stringBinaryTag("minecraft:dirt"));

        assertEquals(palette(mixed), palette(ChunkMigration.migrate(mixed, 5141)));
        assertEquals(palette(names), palette(ChunkMigration.migrate(names, 5141)));
    }
}
