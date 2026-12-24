package net.onelitefeather.falco.anvil;

import org.jetbrains.annotations.ApiStatus;

import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.LongArrayBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;

/**
 * The {@link SectionCodec} class converts between a palette container of the Anvil format and the
 * {@link PaletteData} representation the loader works with.
 * <p>
 * A palette container is the shape the format uses for the blocks and the biomes of a section. It
 * holds a list of named entries and an optional array of packed indices which reference them. A
 * container without the array describes a section in which every entry holds the same value.
 * </p>
 * <p>
 * The class is stateless so it can be used from every thread that loads or saves a chunk.
 * </p>
 *
 * <p>
 * This type is experimental. The Anvil loader is new and its API may still change while it is
 * being validated against real worlds.
 * </p>
 *
 * @author TheMeinerLP
 * @version 1.0.0
 * @since 0.1.0
 */
@ApiStatus.Experimental
public final class SectionCodec {

    private static final String PALETTE_KEY = "palette";
    private static final String DATA_KEY = "data";
    private static final String NAME_KEY = "Name";
    private static final String PROPERTIES_KEY = "Properties";

    /**
     * The first data version in which the game reads a block from {@link #ID_KEY} and
     * {@link #LOWERCASE_PROPERTIES_KEY}. It replaces an entry without them with air.
     */
    private static final int BLOCK_KEYS_DATA_VERSION = 5006;
    private static final String ID_KEY = "id";
    private static final String LOWERCASE_PROPERTIES_KEY = "properties";

    /**
     * The key under which NBT stores an element of a mixed list which is not a compound itself.
     */
    private static final String WRAPPER_KEY = "";

    private SectionCodec() {
    }

    /**
     * Reads a palette container and resolves every entry of it.
     * <p>
     * Every form the game has stored a block in is accepted, whatever version the chunk carries:
     * a compound with {@code Name} and {@code Properties}, one with {@code id} and
     * {@code properties}, and a bare name for a block in its default state.
     * </p>
     *
     * @param container       the palette container to read
     * @param resolver        the resolver which translates the names into ids
     * @param entryCount      the amount of entries the section holds
     * @param minBitsPerEntry the smallest amount of bits the palette type allows
     * @return the palette representation of the container
     * @throws ChunkDataException if the container is malformed
     */
    public static PaletteData decode(CompoundBinaryTag container, PaletteEntryResolver resolver, int entryCount, int minBitsPerEntry) throws ChunkDataException {
        ListBinaryTag entries = container.get(PALETTE_KEY) instanceof ListBinaryTag list
                && list.elementType() == BinaryTagTypes.STRING
                ? list
                : NbtReads.list(container, PALETTE_KEY, BinaryTagTypes.COMPOUND);

        if (entries.size() == 0) {
            throw new ChunkDataException(ChunkDataException.Reason.EMPTY_PALETTE,
                    "The palette container holds an empty palette");
        }

        int[] palette = new int[entries.size()];

        for (int index = 0; index < palette.length; index++) {
            palette[index] = resolveBlock(entries.get(index), resolver);
        }

        BinaryTag data = container.get(DATA_KEY);

        if (data == null) {
            return PaletteData.read(palette, null, entryCount, minBitsPerEntry);
        }
        if (!(data instanceof LongArrayBinaryTag packed)) {
            throw new ChunkDataException(ChunkDataException.Reason.PALETTE_DATA_NOT_LONG_ARRAY,
                    "The palette container holds a data entry which is not a long array");
        }
        return PaletteData.read(palette, NbtReads.longArray(packed), entryCount, minBitsPerEntry);
    }

    /**
     * Resolves a single entry of a block palette.
     *
     * @param entry    the entry, either a name or a compound
     * @param resolver the resolver which translates the name into an id
     * @return the id of the block
     * @throws ChunkDataException if the entry holds no name
     */
    private static int resolveBlock(BinaryTag entry, PaletteEntryResolver resolver) throws ChunkDataException {
        if (entry instanceof StringBinaryTag name) {
            return resolver.toId(name.value(), null);
        }

        CompoundBinaryTag block = (CompoundBinaryTag) entry;

        if (block.get(WRAPPER_KEY) instanceof StringBinaryTag name) {
            return resolver.toId(name.value(), null);
        }
        if (block.get(ID_KEY) != null) {
            return resolver.toId(NbtReads.string(block, ID_KEY),
                    NbtReads.optionalCompound(block, LOWERCASE_PROPERTIES_KEY));
        }
        return resolver.toId(NbtReads.string(block, NAME_KEY), NbtReads.optionalCompound(block, PROPERTIES_KEY));
    }

    /**
     * Reads a biome palette container and resolves every entry of it.
     * <p>
     * The format stores the biome palette as a list of plain names while the block palette holds a
     * compound with a name and optional properties, so both shapes need their own conversion.
     * </p>
     *
     * @param container       the palette container to read
     * @param resolver        the resolver which translates the names into ids
     * @param entryCount      the amount of entries the section holds
     * @param minBitsPerEntry the smallest amount of bits the palette type allows
     * @return the palette representation of the container
     * @throws ChunkDataException if the container is malformed
     */
    public static PaletteData decodeBiomes(CompoundBinaryTag container, PaletteEntryResolver resolver, int entryCount, int minBitsPerEntry) throws ChunkDataException {
        ListBinaryTag entries = NbtReads.list(container, PALETTE_KEY, BinaryTagTypes.STRING);

        if (entries.size() == 0) {
            throw new ChunkDataException(ChunkDataException.Reason.EMPTY_PALETTE,
                    "The biome palette container holds an empty palette");
        }

        int[] palette = new int[entries.size()];

        for (int index = 0; index < palette.length; index++) {
            palette[index] = resolver.toId(entries.getString(index), null);
        }

        BinaryTag data = container.get(DATA_KEY);

        if (data == null) {
            return PaletteData.read(palette, null, entryCount, minBitsPerEntry);
        }
        if (!(data instanceof LongArrayBinaryTag packed)) {
            throw new ChunkDataException(ChunkDataException.Reason.PALETTE_DATA_NOT_LONG_ARRAY,
                    "The biome palette container holds a data entry which is not a long array");
        }
        return PaletteData.read(palette, NbtReads.longArray(packed), entryCount, minBitsPerEntry);
    }

    /**
     * Writes the given palette representation into a biome palette container.
     *
     * @param data     the palette representation to write
     * @param resolver the resolver which describes the ids
     * @return the created palette container
     */
    public static CompoundBinaryTag encodeBiomes(PaletteData data, PaletteEntryResolver resolver) {
        ListBinaryTag.Builder<StringBinaryTag> entries = ListBinaryTag.builder(BinaryTagTypes.STRING);

        for (int id : data.palette()) {
            entries.add(StringBinaryTag.stringBinaryTag(NbtReads.optionalString(resolver.toEntry(id), NAME_KEY)));
        }

        CompoundBinaryTag.Builder container = CompoundBinaryTag.builder().put(PALETTE_KEY, entries.build());
        long[] packed = data.packed();

        if (packed != null) {
            container.put(DATA_KEY, LongArrayBinaryTag.longArrayBinaryTag(packed));
        }
        return container.build();
    }

    /**
     * Writes the given palette representation into a palette container.
     * A representation which holds a single value is written without a data array, which is the
     * shape the format uses for a uniform section.
     * <p>
     * The entries are written as the resolver describes them, with the keys the game read before
     * data version 5006. Use {@link #encode(PaletteData, PaletteEntryResolver, int)} for a chunk
     * which carries a newer version.
     * </p>
     *
     * @param data     the palette representation to write
     * @param resolver the resolver which describes the ids
     * @return the created palette container
     */
    public static CompoundBinaryTag encode(PaletteData data, PaletteEntryResolver resolver) {
        return encode(data, resolver, BLOCK_KEYS_DATA_VERSION - 1);
    }

    /**
     * Writes the given palette representation into a palette container, in the form the game reads
     * in the given data version.
     * <p>
     * A resolver describes a block with {@code Name} and {@code Properties} for every version. The
     * keys are translated here, so a custom resolver does not have to know about the change.
     * </p>
     *
     * @param data        the palette representation to write
     * @param resolver    the resolver which describes the ids
     * @param dataVersion the data version of the chunk the container belongs to
     * @return the created palette container
     * @since 3.0.5
     */
    public static CompoundBinaryTag encode(PaletteData data, PaletteEntryResolver resolver, int dataVersion) {
        ListBinaryTag.Builder<CompoundBinaryTag> entries = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);

        for (int id : data.palette()) {
            CompoundBinaryTag entry = resolver.toEntry(id);

            if (dataVersion >= BLOCK_KEYS_DATA_VERSION) {
                entry = rename(rename(entry, NAME_KEY, ID_KEY), PROPERTIES_KEY, LOWERCASE_PROPERTIES_KEY);
            }
            entries.add(entry);
        }

        CompoundBinaryTag.Builder container = CompoundBinaryTag.builder().put(PALETTE_KEY, entries.build());
        long[] packed = data.packed();

        if (packed != null) {
            container.put(DATA_KEY, LongArrayBinaryTag.longArrayBinaryTag(packed));
        }
        return container.build();
    }

    private static CompoundBinaryTag rename(CompoundBinaryTag entry, String oldKey, String newKey) {
        BinaryTag value = entry.get(oldKey);
        return value == null ? entry : entry.remove(oldKey).put(newKey, value);
    }
}
