package net.onelitefeather.falco.anvil;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.testing.Env;
import net.minestom.testing.extension.MicrotusExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the chunk loader against a running Minestom environment. The tests cover the round trip
 * of a chunk through the region file which is the behaviour the loader exists for.
 *
 * @author TheMeinerLP
 * @version 1.0.0
 * @since 0.1.0
 */
@ExtendWith(MicrotusExtension.class)
class FalcoAnvilLoaderIntegrationTest {

    private static final Key OVERWORLD = Key.key("minecraft:overworld");

    @TempDir
    private Path worldRoot;

    /**
     * Creates a loader for the temporary world of the test.
     *
     * @return the created loader
     */
    private FalcoAnvilLoader loader() {
        return new FalcoAnvilLoader(this.worldRoot, OVERWORLD);
    }

    @Test
    void testLoadingAnAbsentChunkReturnsNull(Env env) throws Exception {
        try (FalcoAnvilLoader loader = loader()) {
            Instance instance = env.createEmptyInstance(loader);

            assertNull(loader.loadChunk(instance, 0, 0));
        }
    }

    @Test
    void testTheLoaderReportsParallelSupport() throws Exception {
        try (FalcoAnvilLoader loader = loader()) {
            assertTrue(loader.supportsParallelLoading());
            assertTrue(loader.supportsParallelSaving());
        }
    }

    @Test
    void testASavedChunkKeepsItsBlocks(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(2, 3).join();
        place(chunk, 0, 40, 0, Block.STONE);
        place(chunk, 5, 41, 7, Block.DIRT);
        place(chunk, 15, 42, 15, Block.OAK_PLANKS);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader reader = loader()) {
            Chunk loaded = reader.loadChunk(instance, 2, 3);

            assertNotNull(loaded);
            assertEquals(Block.STONE, blockAt(loaded, 0, 40, 0));
            assertEquals(Block.DIRT, blockAt(loaded, 5, 41, 7));
            assertEquals(Block.OAK_PLANKS, blockAt(loaded, 15, 42, 15));
            assertEquals(Block.AIR, blockAt(loaded, 1, 40, 0));
        }
    }

    @Test
    void testASavedChunkNamesItsBlocksTheWayTheCurrentGameReadsThem(Env env) throws Exception {
        // The game replaces an entry whose keys it does not know with air, without refusing the chunk.
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        place(chunk, 0, 40, 0, Block.OAK_LOG.withProperty("axis", "x"));

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        List<CompoundBinaryTag> entries = new ArrayList<>();
        for (BinaryTag section : readStoredChunk(0, 0).getList("sections")) {
            ((CompoundBinaryTag) section).getCompound("block_states").getList("palette")
                    .forEach(entry -> entries.add((CompoundBinaryTag) entry));
        }

        assertTrue(entries.stream().noneMatch(entry -> entry.get("Name") != null || entry.get("Properties") != null));
        assertTrue(entries.contains(CompoundBinaryTag.builder()
                .putString("id", "minecraft:oak_log")
                .put("properties", CompoundBinaryTag.builder().putString("axis", "x").build())
                .build()), "the log is missing in " + entries);
    }

    @Test
    void testASectionWithoutLightCarriesNoLightArray(Env env) throws Exception {
        // The game fails the whole chunk on a light array which is not 2048 bytes long.
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        byte[] light = new byte[2048];
        light[5] = 7;
        chunk.lockWriteLock();
        try {
            chunk.getSection(3).setBlockLight(light);
        } finally {
            chunk.unlockWriteLock();
        }

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        int lit = 0;
        for (BinaryTag tag : readStoredChunk(0, 0).getList("sections")) {
            CompoundBinaryTag section = (CompoundBinaryTag) tag;
            for (String key : List.of("SkyLight", "BlockLight")) {
                if (section.get(key) != null) {
                    assertEquals(2048, section.getByteArray(key).length);
                    lit++;
                }
            }
        }
        assertEquals(1, lit, "only the light that exists is stored");
    }

    @Test
    void testTheRegionFileIsCreatedInTheDimensionDirectory(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        place(chunk, 0, 40, 0, Block.STONE);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        Path expected = this.worldRoot.resolve("dimensions/minecraft/overworld/region/r.0.0.mca");
        assertTrue(Files.exists(expected), "expected a region file at " + expected);
    }

    @Test
    void testABlockWithNbtSurvivesTheRoundTrip(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        Block sign = Block.OAK_SIGN.withNbt(CompoundBinaryTag.builder()
                .putString("falco_marker", "kept")
                .build());
        place(chunk, 3, 45, 3, sign);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader reader = loader()) {
            Chunk loaded = reader.loadChunk(instance, 0, 0);

            assertNotNull(loaded);
            Block restored = blockAt(loaded, 3, 45, 3);
            assertEquals(Block.OAK_SIGN.key(), restored.key());
            assertEquals("kept", restored.nbtOrEmpty().getString("falco_marker"));
        }
    }

    @Test
    void testBlockEntitiesAreStoredWithAbsoluteCoordinates(Env env) throws Exception {
        // The format stores the position of a block entity in world coordinates. Writing chunk
        // local ones still round trips through this loader, but the file would not be readable
        // by the game or by any other tool.
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(2, 3).join();
        Block sign = Block.OAK_SIGN.withNbt(CompoundBinaryTag.builder()
                .putString("falco_marker", "kept")
                .build());
        place(chunk, 5, 45, 7, sign);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        CompoundBinaryTag data = readStoredChunk(2, 3);
        ListBinaryTag entities =
                data.getList("block_entities", BinaryTagTypes.COMPOUND);

        assertEquals(1, entities.size());
        CompoundBinaryTag entity = entities.getCompound(0);
        assertEquals(2 * 16 + 5, entity.getInt("x"));
        assertEquals(45, entity.getInt("y"));
        assertEquals(3 * 16 + 7, entity.getInt("z"));
    }

    @Test
    void testABlockEntityInAFarChunkIsRestoredAtItsPosition(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(5, 9).join();
        Block sign = Block.OAK_SIGN.withNbt(CompoundBinaryTag.builder()
                .putString("falco_marker", "far")
                .build());
        place(chunk, 1, 44, 2, sign);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader reader = loader()) {
            Chunk loaded = reader.loadChunk(instance, 5, 9);

            assertNotNull(loaded);
            assertEquals("far", blockAt(loaded, 1, 44, 2).nbtOrEmpty().getString("falco_marker"));
        }
    }

    /**
     * Reads the stored chunk data straight from the region file without using the loader.
     *
     * @param chunkX the absolute chunk x coordinate
     * @param chunkZ the absolute chunk z coordinate
     * @return the stored chunk data
     * @throws IOException if the chunk cannot be read
     */
    private CompoundBinaryTag readStoredChunk(int chunkX, int chunkZ) throws Exception {
        Path region = this.worldRoot.resolve("dimensions/minecraft/overworld/region")
                .resolve("r." + (chunkX >> 5) + "." + (chunkZ >> 5) + ".mca");

        try (RegionFile file = RegionFile.open(region)) {
            RegionFile.RawChunk raw = file.readRaw(chunkX, chunkZ);
            assertNotNull(raw);
            return BinaryTagIO.unlimitedReader().read(
                    new ByteArrayInputStream(raw.decompress()),
                    BinaryTagIO.Compression.NONE
            );
        }
    }

    @Test
    void testBlocksWithPropertiesKeepThem(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(1, 1).join();
        Block slab = Block.OAK_SLAB.withProperty("type", "top");
        place(chunk, 4, 44, 4, slab);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader reader = loader()) {
            Chunk loaded = reader.loadChunk(instance, 1, 1);

            assertNotNull(loaded);
            assertEquals("top", blockAt(loaded, 4, 44, 4).getProperty("type"));
        }
    }

    @Test
    void testSavingManyChunksInParallelKeepsEveryOne(Env env) throws IOException {
        Instance instance = env.createEmptyInstance(loader());
        List<Chunk> chunks = new ArrayList<>();

        for (int x = 0; x < 4; x++) {
            for (int z = 0; z < 4; z++) {
                Chunk chunk = instance.loadChunk(x, z).join();
                place(chunk, 0, 40, 0, Block.STONE);
                place(chunk, 1, 40, 0, x + z == 0 ? Block.DIRT : Block.OAK_PLANKS);
                chunks.add(chunk);
            }
        }

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunks(chunks);
        }

        try (FalcoAnvilLoader reader = loader()) {
            for (Chunk chunk : chunks) {
                Chunk loaded = reader.loadChunk(instance, chunk.getChunkX(), chunk.getChunkZ());

                assertNotNull(loaded, "chunk " + chunk.getChunkX() + "/" + chunk.getChunkZ() + " is missing");
                assertEquals(Block.STONE, blockAt(loaded, 0, 40, 0));
            }
        }
    }

    @Test
    void testLoadingInParallelReturnsEveryChunk(Env env) throws IOException, InterruptedException, ExecutionException {
        Instance instance = env.createEmptyInstance(loader());
        List<Chunk> chunks = new ArrayList<>();

        for (int x = 0; x < 4; x++) {
            Chunk chunk = instance.loadChunk(x, 0).join();
            place(chunk, 0, 40, 0, Block.STONE);
            chunks.add(chunk);
        }

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunks(chunks);
        }

        try (FalcoAnvilLoader reader = loader();
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Chunk>> futures = new ArrayList<>();

            for (int x = 0; x < 4; x++) {
                int chunkX = x;
                futures.add(executor.submit(() -> reader.loadChunk(instance, chunkX, 0)));
            }
            for (Future<Chunk> future : futures) {
                assertNotNull(future.get());
            }
        }
    }

    @Test
    void testTheDiagnosticsCountTheProcessedChunks(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        place(chunk, 0, 40, 0, Block.STONE);

        try (FalcoAnvilLoader loader = loader()) {
            loader.saveChunk(chunk);
            loader.loadChunk(instance, 0, 0);

            assertEquals(1, loader.diagnostics().chunksSaved());
            assertEquals(1, loader.diagnostics().chunksLoaded());
            assertEquals(0, loader.diagnostics().errors());
        }
    }

    @Test
    void testACorruptedChunkFailsInsteadOfLookingAbsent(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        place(chunk, 0, 40, 0, Block.STONE);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        // Overwrite the payload with bytes which are not a valid compressed chunk. Reporting this
        // as an absent chunk would make the server regenerate it and overwrite the real data.
        Path region = this.worldRoot.resolve("dimensions/minecraft/overworld/region/r.0.0.mca");
        byte[] bytes = Files.readAllBytes(region);
        Arrays.fill(bytes, RegionConstants.HEADER_SIZE + 5, bytes.length, (byte) 0x7F);
        Files.write(region, bytes);

        try (FalcoAnvilLoader reader = loader()) {
            // The test environment turns a reported exception into an assertion error, so the test
            // asserts on the propagation itself instead of on a concrete type. What matters is that
            // the call does not return null, which would make the server regenerate the chunk.
            Throwable failure = assertThrows(Throwable.class, () -> reader.loadChunk(instance, 0, 0));

            assertNotNull(failure);
            assertEquals(1, reader.diagnostics().errors());
        }
    }

    @Test
    void testABlockHandlerSurvivesTheRoundTrip(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        BlockHandler handler =
                MinecraftServer.getBlockManager().getHandlerOrDummy("minecraft:sign");
        place(chunk, 6, 46, 6, Block.OAK_SIGN.withHandler(handler));

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader reader = loader()) {
            Chunk loaded = reader.loadChunk(instance, 0, 0);

            assertNotNull(loaded);
            Block restored = blockAt(loaded, 6, 46, 6);
            assertNotNull(restored.handler(), "the block handler must be restored");
            assertEquals("minecraft:sign", restored.handler().getKey().asString());
        }
    }

    @Test
    void testTheHandlerIdIsNotKeptAsBlockNbt(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        BlockHandler handler =
                MinecraftServer.getBlockManager().getHandlerOrDummy("minecraft:sign");
        place(chunk, 7, 46, 7, Block.OAK_SIGN.withHandler(handler));

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader reader = loader()) {
            Chunk loaded = reader.loadChunk(instance, 0, 0);

            assertNotNull(loaded);
            // The position and the handler id belong to the file format, not to the block itself.
            assertEquals("", blockAt(loaded, 7, 46, 7).nbtOrEmpty().getString("id"));
        }
    }

    @Test
    void testUnloadingEveryChunkOfARegionClosesItsFile(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());

        try (FalcoAnvilLoader loader = loader()) {
            Chunk first = instance.loadChunk(0, 0).join();
            Chunk second = instance.loadChunk(1, 0).join();
            place(first, 0, 40, 0, Block.STONE);
            place(second, 0, 40, 0, Block.STONE);
            loader.saveChunk(first);
            loader.saveChunk(second);

            Chunk loadedFirst = loader.loadChunk(instance, 0, 0);
            Chunk loadedSecond = loader.loadChunk(instance, 1, 0);
            assertNotNull(loadedFirst);
            assertNotNull(loadedSecond);
            assertEquals(1, loader.openRegionCount());

            loader.unloadChunk(loadedFirst);
            assertEquals(1, loader.openRegionCount(), "the file is still used by the second chunk");

            loader.unloadChunk(loadedSecond);
            assertEquals(0, loader.openRegionCount(), "the last chunk of the region was unloaded");
        }
    }

    @Test
    void testAnUnloadedChunkCanBeLoadedAgain(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());

        try (FalcoAnvilLoader loader = loader()) {
            Chunk chunk = instance.loadChunk(0, 0).join();
            place(chunk, 0, 40, 0, Block.STONE);
            loader.saveChunk(chunk);

            Chunk loaded = loader.loadChunk(instance, 0, 0);
            assertNotNull(loaded);
            loader.unloadChunk(loaded);

            Chunk again = loader.loadChunk(instance, 0, 0);

            assertNotNull(again);
            assertEquals(Block.STONE, blockAt(again, 0, 40, 0));
        }
    }

    @Test
    void testTheAmountOfOpenRegionFilesStaysBounded(Env env) throws Exception {
        // Chunks are unloaded without telling the loader which of its region files became unused,
        // so the loader has to bound the amount of open files itself instead of counting users.
        Instance instance = env.createEmptyInstance(loader());

        try (FalcoAnvilLoader loader = new FalcoAnvilLoader(this.worldRoot, OVERWORLD, 2)) {
            for (int region = 0; region < 5; region++) {
                Chunk chunk = instance.loadChunk(region * 32, 0).join();
                place(chunk, 0, 40, 0, Block.STONE);
                loader.saveChunk(chunk);
            }

            assertTrue(loader.openRegionCount() <= 2, "expected at most two open region files but found " + loader.openRegionCount());
        }
    }

    @Test
    void testAChunkStaysReadableAfterItsRegionFileWasEvicted(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());

        try (FalcoAnvilLoader loader = new FalcoAnvilLoader(this.worldRoot, OVERWORLD, 1)) {
            Chunk first = instance.loadChunk(0, 0).join();
            place(first, 0, 40, 0, Block.STONE);
            loader.saveChunk(first);

            Chunk second = instance.loadChunk(64, 0).join();
            place(second, 0, 40, 0, Block.DIRT);
            loader.saveChunk(second);

            // The first region file was evicted by now and has to be reopened transparently.
            Chunk reloaded = loader.loadChunk(instance, 0, 0);

            assertNotNull(reloaded);
            assertEquals(Block.STONE, blockAt(reloaded, 0, 40, 0));
        }
    }

    @Test
    void testAChunkWithoutARegionFileIsCountedAsSkipped(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());

        try (FalcoAnvilLoader loader = loader()) {
            assertNull(loader.loadChunk(instance, 0, 0));

            assertEquals(1, loader.diagnostics().chunksSkippedWithoutRegionFile());
            assertEquals(0, loader.diagnostics().chunksSkippedWithoutEntry());
            assertEquals(0, loader.diagnostics().chunksSkippedAsPartial());
        }
    }

    @Test
    void testAChunkWithoutAnEntryInItsRegionFileIsCountedAsSkipped(Env env) throws Exception {
        // The region file exists because a neighbour of the chunk was written into it, so the two
        // reasons "no file at all" and "no entry in the file" can only be told apart by the counter.
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(0, 0).join();
        place(chunk, 0, 40, 0, Block.STONE);

        try (FalcoAnvilLoader writer = loader()) {
            writer.saveChunk(chunk);
        }

        try (FalcoAnvilLoader loader = loader()) {
            assertNull(loader.loadChunk(instance, 1, 1));

            assertEquals(0, loader.diagnostics().chunksSkippedWithoutRegionFile());
            assertEquals(1, loader.diagnostics().chunksSkippedWithoutEntry());
            assertEquals(0, loader.diagnostics().chunksSkippedAsPartial());
        }
    }

    @Test
    void testAPartiallyGeneratedChunkIsCountedUnderItsStatus(Env env) throws Exception {
        // minecraft:features is what a chunk carries which the game generated but never finished,
        // and it is the value a user has to see instead of a bare "not fully generated".
        Instance instance = env.createEmptyInstance(loader());
        writeRawChunk(0, 0, CompoundBinaryTag.builder()
                .putString("Status", "minecraft:features")
                .build());
        writeRawChunk(1, 0, CompoundBinaryTag.builder()
                .putString("Status", "minecraft:features")
                .build());
        writeRawChunk(2, 0, CompoundBinaryTag.builder()
                .putString("status", "minecraft:noise")
                .build());

        try (FalcoAnvilLoader loader = loader()) {
            assertNull(loader.loadChunk(instance, 0, 0));
            assertNull(loader.loadChunk(instance, 1, 0));
            assertNull(loader.loadChunk(instance, 2, 0));

            assertEquals(3, loader.diagnostics().chunksSkippedAsPartial());
            assertEquals(
                    Map.of("minecraft:features", 2L, "minecraft:noise", 1L),
                    loader.diagnostics().partialChunkStatuses()
            );
            assertEquals(0, loader.diagnostics().chunksSkippedWithoutRegionFile());
            assertEquals(0, loader.diagnostics().chunksSkippedWithoutEntry());
        }
    }

    @Test
    void testTheResolvedRegionDirectoryIsTheDimensionOne() throws Exception {
        Files.createDirectories(this.worldRoot.resolve("dimensions/minecraft/overworld/region"));

        try (FalcoAnvilLoader loader = loader()) {
            assertEquals(this.worldRoot.resolve("dimensions/minecraft/overworld/region"), loader.regionDirectory());
            assertFalse(loader.legacyLayout());
        }
    }

    @Test
    void testTheResolvedRegionDirectoryFallsBackToTheOlderLayout() throws Exception {
        Files.createDirectories(this.worldRoot.resolve("region"));

        try (FalcoAnvilLoader loader = loader()) {
            assertEquals(this.worldRoot.resolve("region"), loader.regionDirectory());
            assertTrue(loader.legacyLayout());
        }
    }

    @Test
    void testAnEmptyDimensionDirectoryStillWinsOverAFilledOlderOne(Env env) throws Exception {
        // This is the trap the diagnostics exist for, not a behaviour anybody decided on: an empty
        // dimension directory next to a filled 'region' one sends the loader looking into the empty
        // one while every tool which scans the world finds the chunks in the other. The test pins
        // the behaviour so a later fix has to change it deliberately, and it checks that the
        // counters name what happened.
        Instance instance = env.createEmptyInstance(loader());
        Files.createDirectories(this.worldRoot.resolve("dimensions/minecraft/overworld/region"));
        Files.createDirectories(this.worldRoot.resolve("region"));

        try (FalcoAnvilLoader loader = loader()) {
            assertEquals(this.worldRoot.resolve("dimensions/minecraft/overworld/region"), loader.regionDirectory());
            assertNull(loader.loadChunk(instance, 0, 0));
            assertEquals(1, loader.diagnostics().chunksSkippedWithoutRegionFile());
        }
    }

    /**
     * Writes chunk data straight into the region file of the temporary world.
     * <p>
     * The loader itself only ever writes a chunk which is fully generated, so a chunk with any
     * other status has to be placed by hand.
     * </p>
     *
     * @param chunkX the absolute chunk x coordinate
     * @param chunkZ the absolute chunk z coordinate
     * @param data   the chunk data to store
     * @throws IOException if the chunk cannot be written
     */
    private void writeRawChunk(int chunkX, int chunkZ, CompoundBinaryTag data) throws Exception {
        Path directory = this.worldRoot.resolve("dimensions/minecraft/overworld/region");
        Files.createDirectories(directory);
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        BinaryTagIO.writer().writeNamed(
                Map.entry("", data), target, BinaryTagIO.Compression.NONE
        );

        try (RegionFile file = RegionFile.open(directory.resolve("r." + (chunkX >> 5) + "." + (chunkZ >> 5) + ".mca"))) {
            file.writeRaw(chunkX, chunkZ, ChunkCompression.ZLIB, ChunkCompression.ZLIB.compress(target.toByteArray()));
        }
    }

    @Test
    void testAPreRootLayoutChunkIsRefusedInsteadOfReadAsAir(Env env) throws Exception {
        // A custom (swallowing) exception handler is required here, not just style: the default
        // handler reaches MinecraftServer's exception manager, which the test environment turns
        // into its own "Server threw exception" assertion failure before the loader's own exception
        // ever reaches this lambda. See testACorruptedChunkFailsInsteadOfLookingAbsent for the same
        // trap hit head-on.
        CompoundBinaryTag legacy = CompoundBinaryTag.builder()
                .put("Level", CompoundBinaryTag.builder()
                        .putString("Status", "minecraft:full")
                        .put("Sections", ListBinaryTag.empty())
                        .build())
                .build();
        writeRawChunk(3, 3, legacy);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            AnvilChunkException failure = assertThrows(AnvilChunkException.class,
                    () -> loader.loadChunk(instance, 3, 3));
            ChunkDataException cause = assertInstanceOf(ChunkDataException.class, failure.getCause());
            assertEquals(ChunkDataException.Reason.UNSUPPORTED_CHUNK_VERSION, cause.reason());
            // This chunk carries no DataVersion at all, so the version breakdown has to file it under
            // the "<none>" bucket rather than under a literal "-1" — the two mean different things,
            // and only the diagnostics assertion here can tell them apart.
            assertEquals(Map.of(AnvilDiagnostics.UNKNOWN_DATA_VERSION, 1L), diagnostics.unsupportedChunkVersions());
        }
    }

    @Test
    void testAFullChunkWithoutSectionsIsRefusedInsteadOfReadAsAir(Env env) throws Exception {
        // The remaining third of the air hole #45 half closed. This chunk is in the current layout
        // and carries a current DataVersion, so the version guard has nothing to object to, and it
        // claims to be fully generated, so the status check waves it through. What it does not carry
        // is block data of any kind: NbtReads.optionalList answers a missing "sections" key with an
        // empty list, decodeSections produces nothing from that, and the caller receives a chunk of
        // air that reports itself as loaded. A save then writes that emptiness back over whatever
        // the region file still held.
        CompoundBinaryTag hollow = CompoundBinaryTag.builder()
                .putInt("DataVersion", 4000)
                .putString("Status", "minecraft:full")
                .build();
        writeRawChunk(9, 9, hollow);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            AnvilChunkException failure = assertThrows(AnvilChunkException.class,
                    () -> loader.loadChunk(instance, 9, 9));
            ChunkDataException cause = assertInstanceOf(ChunkDataException.class, failure.getCause());
            assertEquals(ChunkDataException.Reason.MISSING_OR_MISTYPED_KEY, cause.reason());

            // The counters matter as much as the exception. The defect's signature was a chunk that
            // counted as loaded while carrying nothing, so a fix that threw but still counted it as
            // loaded would leave the misleading half of the report in place.
            assertEquals(0, diagnostics.chunksLoaded());
            assertEquals(1, diagnostics.errors());
        }
    }

    @Test
    void testAChunkThatIsNotFullyGeneratedIsStillOnlySkipped(Env env) throws Exception {
        // The counterpart of the test above, and the reason this check cannot live in the version
        // policy: a chunk that is honestly unfinished carries no sections either, and that
        // combination is not a contradiction but the normal state of a world edge. It has to stay a
        // skip, not become an error.
        CompoundBinaryTag unfinished = CompoundBinaryTag.builder()
                .putInt("DataVersion", 4000)
                .putString("Status", "minecraft:carvers")
                .build();
        writeRawChunk(10, 10, unfinished);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNull(loader.loadChunk(instance, 10, 10));
            assertEquals(0, diagnostics.errors());
            assertEquals(1, diagnostics.chunksSkippedAsPartial());
        }
    }

    @Test
    void testAFullChunkWithoutANamespaceIsRead(Env env) throws Exception {
        // Minecraft namespaced the chunk status in 1.20.2. Everything a world wrote before that
        // carries a bare "full", and comparing the stored value against the single literal
        // "minecraft:full" turned every such chunk into air the client was handed without a single
        // error being counted. DataVersion 3337 is 1.20.1, a version well above the loader's floor:
        // the chunk is perfectly readable, only its status is spelled the older way.
        CompoundBinaryTag bare = CompoundBinaryTag.builder()
                .putInt("DataVersion", 3337)
                .putString("Status", "full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(12, 12, bare);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNotNull(loader.loadChunk(instance, 12, 12));
            assertEquals(1, diagnostics.chunksLoaded());
            assertEquals(0, diagnostics.chunksSkippedAsPartial());
            assertEquals(0, diagnostics.errors());
        }
    }

    @Test
    void testAFullChunkWithTheNamespaceIsStillRead(Env env) throws Exception {
        // The other half of the same decision. Widening the check must not cost the spelling every
        // world written since 1.20.2 -- and the one this loader writes itself -- actually uses.
        CompoundBinaryTag namespaced = CompoundBinaryTag.builder()
                .putInt("DataVersion", 4440)
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(13, 13, namespaced);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNotNull(loader.loadChunk(instance, 13, 13));
            assertEquals(1, diagnostics.chunksLoaded());
            assertEquals(0, diagnostics.chunksSkippedAsPartial());
        }
    }

    @Test
    void testAPartialChunkWithoutANamespaceIsStillRefused(Env env) throws Exception {
        // The risk in accepting the bare spelling is accepting it for every status rather than for
        // "full" alone. A pre-1.20.2 world holds genuinely unfinished chunks under bare names too --
        // "structure_starts" is the one the measured world held 3617 of -- and those still have to be
        // skipped, in either spelling, and still have to be counted under the name they were stored
        // with rather than under a normalised one a reader would not find in their region file.
        writeRawChunk(14, 14, CompoundBinaryTag.builder()
                .putInt("DataVersion", 3337)
                .putString("Status", "structure_starts")
                .build());
        writeRawChunk(15, 15, CompoundBinaryTag.builder()
                .putInt("DataVersion", 4440)
                .putString("Status", "minecraft:structure_starts")
                .build());

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNull(loader.loadChunk(instance, 14, 14));
            assertNull(loader.loadChunk(instance, 15, 15));
            assertEquals(2, diagnostics.chunksSkippedAsPartial());
            assertEquals(
                    Map.of("structure_starts", 1L, "minecraft:structure_starts", 1L),
                    diagnostics.partialChunkStatuses()
            );
            assertEquals(0, diagnostics.chunksLoaded());
            assertEquals(0, diagnostics.errors());
        }
    }

    @Test
    void testAChunkWithoutAStatusIsStillRead(Env env) throws Exception {
        // A world written by a tool which stores no status at all stays readable in its entirety,
        // which is the reason the null case exists. Parsing the status as a key must not turn the
        // absence of one into a parse failure.
        CompoundBinaryTag statusless = CompoundBinaryTag.builder()
                .putInt("DataVersion", 3337)
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(16, 16, statusless);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNotNull(loader.loadChunk(instance, 16, 16));
            assertEquals(1, diagnostics.chunksLoaded());
            assertEquals(0, diagnostics.chunksSkippedAsPartial());
        }
    }

    @Test
    void testAStatusWhichIsNotAKeyIsSkippedRatherThanThrown(Env env) throws Exception {
        // Reading the status as a key introduces a third answer the string comparison never had: the
        // value is neither "full" nor a name of an unfinished stage, it is not a resource location at
        // all. Key.key would throw on it, and an exception here would turn a single bad byte in one
        // chunk into a failed load the caller has to handle. The chunk is refused instead, counted as
        // partial under the exact value that was stored, which is what a reader needs to find it.
        writeRawChunk(17, 17, CompoundBinaryTag.builder()
                .putInt("DataVersion", 3337)
                .putString("Status", "Not A Status")
                .put("sections", ListBinaryTag.empty())
                .build());

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNull(loader.loadChunk(instance, 17, 17));
            assertEquals(0, diagnostics.errors());
            assertEquals(0, diagnostics.chunksLoaded());
            assertEquals(1, diagnostics.chunksSkippedAsPartial());
            assertEquals(Map.of("Not A Status", 1L), diagnostics.partialChunkStatuses());
        }
    }

    @Test
    void testAFullChunkWithAnEmptySectionListIsAccepted(Env env) throws Exception {
        // Where the new check deliberately stops. An empty list is a statement — something wrote
        // "this chunk has no sections" — while an absent key is the absence of a statement, and only
        // the second is the contradiction being refused. Drawing the line at the key rather than at
        // the resulting block count is also what keeps this from rejecting a legitimately empty
        // chunk written by some other tool.
        CompoundBinaryTag empty = CompoundBinaryTag.builder()
                .putInt("DataVersion", 4000)
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(11, 11, empty);

        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNotNull(loader.loadChunk(instance, 11, 11));
        }
    }

    @Test
    void testAChunkBelowTheFloorIsRefused(Env env) throws Exception {
        CompoundBinaryTag old = CompoundBinaryTag.builder()
                .putInt("DataVersion", 2724)
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(4, 4, old);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            AnvilChunkException failure = assertThrows(AnvilChunkException.class,
                    () -> loader.loadChunk(instance, 4, 4));
            ChunkDataException cause = assertInstanceOf(ChunkDataException.class, failure.getCause());
            assertEquals(ChunkDataException.Reason.UNSUPPORTED_CHUNK_VERSION, cause.reason());
            assertEquals(Map.of("2724", 1L), diagnostics.unsupportedChunkVersions());
            // A refused chunk is counted once through the version breakdown above and once more as
            // a load error, deliberately -- failedLoad's countError() runs in addition to the guard's
            // own reporting, not instead of it. Without this line a change that moved the guard behind
            // failedLoad, or dropped its reporting altogether, would pass unnoticed.
            assertEquals(1, diagnostics.errors());
        }
    }

    @Test
    void testAChunkWithoutAStoredVersionStillLoads(Env env) throws Exception {
        CompoundBinaryTag toolWritten = CompoundBinaryTag.builder()
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(5, 5, toolWritten);

        try (FalcoAnvilLoader loader = loader()) {
            Instance instance = env.createEmptyInstance(loader);

            assertNotNull(loader.loadChunk(instance, 5, 5));
        }
    }

    @Test
    void testAChunkWithNeitherSectionsNorLevelIsNotRefused(Env env) throws Exception {
        // Only the presence of a Level compound makes the pre-1.18 shape, not merely the absence of
        // sections on its own. A chunk that simply has not finished generating yet -- no sections, no
        // Level, just a partial Status -- is not a legacy chunk and must not be caught by the guard.
        // It still comes back as null, but for an unrelated reason further down in loadChunk: it is
        // not fully generated.
        writeRawChunk(6, 6, CompoundBinaryTag.builder().putString("Status", "minecraft:features").build());
        try (FalcoAnvilLoader loader = loader()) {
            assertNull(loader.loadChunk(env.createEmptyInstance(loader), 6, 6));
        }
    }

    @Test
    void testAChunkWithBothSectionsAndLevelIsNotRefused(Env env) throws Exception {
        // A chunk that carries both a root sections list and a Level compound -- plausible leftover
        // from some conversion tool -- is not the legacy shape: the loader reads sections from the
        // root either way. The first half of the guard's condition only fires when sections is
        // genuinely absent, so this fixture has to load normally rather than being refused.
        CompoundBinaryTag both = CompoundBinaryTag.builder()
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .put("Level", CompoundBinaryTag.builder()
                        .putString("Status", "minecraft:full")
                        .build())
                .build();
        writeRawChunk(7, 7, both);

        try (FalcoAnvilLoader loader = loader()) {
            assertNotNull(loader.loadChunk(env.createEmptyInstance(loader), 7, 7));
        }
    }

    @Test
    void testAChunkWithADataVersionStoredAsTheWrongTypeIsRefused(Env env) throws Exception {
        // A DataVersion key that holds something other than a number is not "missing": something did
        // write a value there. NbtReads.optionalInteger cannot tell "wrong type" apart from "absent"
        // by itself, both fall back to the same default, so the guard has to make that distinction
        // itself instead of waving a corrupted DataVersion through the path meant for tools that never
        // wrote one at all.
        CompoundBinaryTag malformed = CompoundBinaryTag.builder()
                .putString("DataVersion", "not-a-number")
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(8, 8, malformed);

        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            AnvilChunkException failure = assertThrows(AnvilChunkException.class,
                    () -> loader.loadChunk(instance, 8, 8));
            ChunkDataException cause = assertInstanceOf(ChunkDataException.class, failure.getCause());
            assertEquals(ChunkDataException.Reason.UNSUPPORTED_CHUNK_VERSION, cause.reason());
        }
    }

    @Test
    void testAChunkWithANegativeDataVersionIsRefused(Env env) throws Exception {
        // A negative DataVersion is not "missing" either: it is a value someone actually wrote, and it
        // cannot be a real Minecraft data version. Treating "present but negative" the same as "absent"
        // would let a corrupted chunk load as though a tool had simply never stamped a version on it.
        CompoundBinaryTag malformed = CompoundBinaryTag.builder()
                .putInt("DataVersion", -5)
                .putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.empty())
                .build();
        writeRawChunk(9, 9, malformed);

        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            AnvilChunkException failure = assertThrows(AnvilChunkException.class,
                    () -> loader.loadChunk(instance, 9, 9));
            ChunkDataException cause = assertInstanceOf(ChunkDataException.class, failure.getCause());
            assertEquals(ChunkDataException.Reason.UNSUPPORTED_CHUNK_VERSION, cause.reason());
        }
    }

    @Test
    void testASectionsKeyStoredAsTheWrongTypeWithLevelIsRefused(Env env) throws Exception {
        // The layout half of the guard used to ask only whether "sections" was present at all
        // (data.get(SECTIONS_KEY) == null). A root that carries a "sections" key of the wrong type --
        // here a string, sitting next to a full Level compound -- passed that presence check and
        // reached decodeSections, which reads nothing usable from a string and hands back air. The
        // check has to ask what type sections holds, not merely whether the key exists, so a chunk
        // shaped like this is refused instead of silently decoding to air.
        CompoundBinaryTag malformed = CompoundBinaryTag.builder()
                .putString("sections", "not-a-list")
                .put("Level", CompoundBinaryTag.builder()
                        .putString("Status", "minecraft:full")
                        .put("Sections", ListBinaryTag.empty())
                        .build())
                .build();
        writeRawChunk(10, 10, malformed);

        AnvilDiagnostics diagnostics = new AnvilDiagnostics();
        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .diagnostics(diagnostics)
                .exceptionHandler(ignored -> {
                })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            AnvilChunkException failure = assertThrows(AnvilChunkException.class,
                    () -> loader.loadChunk(instance, 10, 10));
            ChunkDataException cause = assertInstanceOf(ChunkDataException.class, failure.getCause());
            assertEquals(ChunkDataException.Reason.UNSUPPORTED_CHUNK_VERSION, cause.reason());
            // No DataVersion was stamped either, so this is the layout branch of the guard, not the
            // version branch -- the same distinction testAPreRootLayoutChunkIsRefusedInsteadOfReadAsAir
            // makes for the plain "sections absent" shape.
            assertEquals(Map.of(AnvilDiagnostics.UNKNOWN_DATA_VERSION, 1L), diagnostics.unsupportedChunkVersions());
        }
    }

    @Test
    void testAPolicyThatAllowsEverythingLetsALegacyChunkThrough(Env env) throws Exception {
        CompoundBinaryTag legacy = CompoundBinaryTag.builder()
                .put("Level", CompoundBinaryTag.builder().put("Sections", ListBinaryTag.empty()).build())
                .putString("Status", "minecraft:full")
                .build();
        writeRawChunk(11, 11, legacy);

        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .versionPolicy((data, minimum) -> { })
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);

            assertNotNull(loader.loadChunk(instance, 11, 11));
        }
    }

    /**
     * Documents the cost of the loader's default: without any {@link ChunkVersionPolicy}, nothing
     * checks a chunk's data version at all, so a pre-{@code 21w43a} chunk which stores its data
     * under {@code Level} is not refused. It loads exactly as it did before this loader ever gained
     * a version guard — as a chunk of air, because {@code sections} is absent from the root. This is
     * a deliberate choice of the project, not a regression: a caller has to opt out of the check
     * explicitly, with {@code versionPolicy(null)}, to reach this behaviour.
     */
    @Test
    void testWithoutAnyPolicyALegacyChunkIsNotChecked(Env env) throws Exception {
        CompoundBinaryTag legacy = CompoundBinaryTag.builder()
                .put("Level", CompoundBinaryTag.builder().put("Sections", ListBinaryTag.empty()).build())
                .putString("Status", "minecraft:full")
                .build();
        writeRawChunk(12, 12, legacy);

        try (FalcoAnvilLoader loader = FalcoAnvilLoader.builder()
                .versionPolicy(null)
                .build(this.worldRoot, OVERWORLD)) {
            Instance instance = env.createEmptyInstance(loader);
            Chunk chunk = loader.loadChunk(instance, 12, 12);

            assertNotNull(chunk);
            // The claim of this test's own javadoc: not merely that a chunk comes back, but that it
            // is the chunk of air the legacy Level layout decodes to when sections is absent and no
            // policy caught it.
            assertEquals(Block.AIR, blockAt(chunk, 0, 40, 0));
        }
    }

    @Test
    void testUnloadingAForeignChunkIsIgnored(Env env) throws Exception {
        Instance instance = env.createEmptyInstance(loader());
        Chunk chunk = instance.loadChunk(9, 9).join();

        try (FalcoAnvilLoader loader = loader()) {
            loader.unloadChunk(chunk);
        }
    }

    /**
     * Places a block in the given chunk while holding its write lock.
     * The block setter of a chunk requires the caller to hold that lock.
     *
     * @param chunk the chunk which receives the block
     * @param x     the x coordinate inside the chunk
     * @param y     the y coordinate of the block
     * @param z     the z coordinate inside the chunk
     * @param block the block to place
     */
    private static void place(Chunk chunk, int x, int y, int z, Block block) {
        chunk.lockWriteLock();
        try {
            chunk.setBlock(x, y, z, block);
        } finally {
            chunk.unlockWriteLock();
        }
    }

    /**
     * Reads a block of the given chunk while holding its read lock.
     * The block getter of a chunk requires the caller to hold that lock.
     *
     * @param chunk the chunk to read
     * @param x     the x coordinate inside the chunk
     * @param y     the y coordinate of the block
     * @param z     the z coordinate inside the chunk
     * @return the block at the given position
     */
    private static Block blockAt(Chunk chunk, int x, int y, int z) {
        chunk.lockReadLock();
        try {
            return chunk.getBlock(x, y, z);
        } finally {
            chunk.unlockReadLock();
        }
    }
}
