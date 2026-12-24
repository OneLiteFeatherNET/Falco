# Supported versions

The versions Falco is built against, the versions it accepts, and the floors it refuses below.

> **This page is a generation target, currently written by hand.**
> Source of truth: the version catalog and Java toolchain in the
> [Falco build](https://github.com/OneLiteFeatherNET/Falco), and the constants in
> [`FalcoAnvilLoader`](https://github.com/OneLiteFeatherNET/Falco/blob/main/falco-anvil/src/main/java/net/onelitefeather/falco/anvil/FalcoAnvilLoader.java).

## Build and runtime

| | Value | Note |
| --- | --- | --- |
| Java | 25 | required to build Falco and to run it |
| Minestom | `2026.10.07-26.2` | resolved through `net.onelitefeather:mycelium-bom` `1.8.9` (`settings.gradle.kts`, `mycelium-bom` `version("bom", "1.8.9")`); `compileOnly`, so a consumer picks its own |

## Chunk data version floor

| | |
| --- | --- |
| Constant | [`FalcoAnvilLoader.DEFAULT_MINIMUM_DATA_VERSION`](https://github.com/OneLiteFeatherNET/Falco/blob/main/falco-anvil/src/main/java/net/onelitefeather/falco/anvil/FalcoAnvilLoader.java) |
| Value | `2844` |
| Corresponds to | Minecraft snapshot `21w43a` |
| Builder slot (read side) | `minimumDataVersion(int)` |
| Builder slot (write side) | `dataVersion(int)` — stamped into every saved chunk; unrelated to the floor |
| Enforced by | `ChunkVersionPolicy`, by default `DefaultChunkVersionPolicy` |

`21w43a` is where a chunk's data moved out of the `Level` compound onto the root compound, under the
key `sections` (`FalcoAnvilLoader.SECTIONS_KEY`, a `private` constant, so it is not linkable).

### What the guard does with each case

| Stored state | Result |
| --- | --- |
| No `sections`, but a `Level` compound | refused — pre-`21w43a` layout, whatever `DataVersion` says |
| Current layout, `DataVersion` absent | accepted |
| Current layout, `DataVersion` wrong type | refused |
| Current layout, `DataVersion` negative | refused |
| Current layout, `DataVersion` below the floor | refused |
| Current layout, `DataVersion` at or above the floor | accepted |
| `Status: minecraft:full` with neither `sections` nor `Level` | refused, `MISSING_OR_MISTYPED_KEY` |
| Current layout, empty `sections` list | accepted |

## Block palette keys

Minecraft renamed the keys of a block palette entry at `DataVersion` `5006`, during the development of
26.3. It replaces an entry whose keys it does not know with air, without refusing the chunk.

| Form of an entry | Read | Written |
| --- | --- | --- |
| `Name` and `Properties` | yes | for a `dataVersion(int)` below `5006` |
| `id` and `properties` | yes | for a `dataVersion(int)` from `5006` |
| a bare name | yes | no |

Falco up to 3.0.4 wrote the first form for every version and reads no other. A world saved by a newer
Falco with a `DataVersion` from `5006` can therefore not be opened with Falco 3.0.4 or older again.

## Compression schemes

| Id | Scheme | Read | Write |
| --- | --- | --- | --- |
| 1 | gzip | yes | no |
| 2 | zlib | yes | yes — always |
| 3 | uncompressed | yes | no |
| 4 | LZ4 | no | no |
| 127 | custom | no | no |

The external bit `0x80` is masked off. Any other id raises `The compression scheme <id> is not
supported. Only gzip (1), zlib (2) and none (3) can be read`
([`ChunkCompression#fromId`](https://github.com/OneLiteFeatherNET/Falco/blob/main/falco-anvil/src/main/java/net/onelitefeather/falco/anvil/ChunkCompression.java)).

## World directory layout

| Layout | Path resolved from the world root |
| --- | --- |
| 26.1 and later | `worldRoot/dimensions/<namespace>/<value>/region` |
| pre-26.1 | `worldRoot/region` — used only when the above does not exist |

## Artefact availability

`falco-bom` is not served for releases before `1.0.0`: it was added after `0.3.0` was cut. A 404 for
`falco-bom` at a version below `1.0.0` is therefore expected, and the modules of those releases are
declared with their own versions. See
[Reference Modules and coordinates](modules-and-coordinates.md) for every coordinate.

Related: [Explanation The chunk version guard](../explanation/the-chunk-version-guard.md) · [How-to Migrate a world from an older version](../how-to/migrate-a-world-from-an-older-version.md) ·
[Reference Modules and coordinates](modules-and-coordinates.md)
