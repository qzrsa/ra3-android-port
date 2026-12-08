#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

/** One instantiated object from the ObjectsList chunk (RA3 v3 records). */
struct MapObject {
    std::string name;
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float angle = 0.0f;
    uint32_t road_type = 0;
    uint16_t version = 0;
};

/** Parse all "Object" child assets from a packed .map. */
std::vector<MapObject> parse_objects(const std::vector<uint8_t>& packed);

/**
 * One named waypoint: the multiplayer spawn table lives here.
 *
 * <p>`MPPositionList` is a red herring - it carries six lobby slots whose
 * payload is the same eleven bytes on every map in the game, with no
 * coordinates at all. The real start positions are `*Waypoints/Waypoint`
 * objects inside the ObjectsList, whose world x/y is the spawn point and whose
 * property dictionary carries the name (`Player_1_Start`, `Player_2_Start`, ...).
 */
struct MapWaypoint {
    std::string name;
    float x = 0.0f;
    float y = 0.0f;
    float angle = 0.0f;
};

/** Parse every waypoint object, whether or not it is a spawn point. */
std::vector<MapWaypoint> parse_waypoints(const std::vector<uint8_t>& packed);

/** Parsed header of a RA3 .map (double RefPack + EAR/CkMp chunk stream). */
struct MapInfo {
    bool ok = false;
    uint32_t packed_size = 0;
    uint32_t outer_size = 0;
    uint32_t inner_size = 0;
    std::string outer_magic;
    std::string inner_magic;
    uint32_t header_a = 0;  // u32 at AssetList + 19
    uint32_t header_b = 0;  // u32 at AssetList + 23
    std::vector<std::string> field_names;
    std::string asset_list_tail_hex;  // first 16 bytes after AssetList header
    std::string error;
};

/** Parse and validate a packed .map entry. */
MapInfo parse_map(const std::vector<uint8_t>& packed);

/** Return the fully decompressed inner chunk stream (for future geometry parsing). */
std::vector<uint8_t> map_inner_stream(const std::vector<uint8_t>& packed);

/** Decoded terrain geometry and a top-down RGBA preview. */
struct TerrainData {
    bool ok = false;
    uint32_t width = 0;
    uint32_t height = 0;
    std::vector<uint16_t> elevations;   // width * height, row major
    std::vector<uint16_t> tiles;        // width * height, blend tile cell index
    std::vector<std::string> texture_names;
    std::vector<uint8_t> rgba;          // width * height * 4, shaded preview
    uint16_t min_elevation = 0;
    uint16_t max_elevation = 0;
    uint32_t chunk_count = 0;

    // 8x8 cells per texture, 32px each, four textures per atlas row.
    uint32_t atlas_width = 0;
    uint32_t atlas_height = 0;
    std::vector<uint8_t> atlas;         // atlas_width * atlas_height * 4
    std::vector<float> tile_u;          // normalized atlas U per tile value
    std::vector<float> tile_v;          // normalized atlas V per tile value
    std::vector<uint32_t> cell_starts;  // first cell of each named texture
    std::vector<uint32_t> cell_counts;  // cell count of each named texture
    /**
     * Second texture of every blend cell, as a tile value into tile_u/tile_v,
     * plus a weight in [0,1]. Empty when the map has no blend table.
     *
     * <p>Source: the per-cell `blends` array (1-based index into the BlendInfo
     * table) and each BlendInfo's `secondaryTextureTile`. Verified on cannes:
     * 76383 of 371475 cells blend, 76350 of them onto a *different* texture
     * (33 coincidental same-texture entries), and the 1-based reading is the
     * only one with zero out-of-range indices. Reading it 0-based leaves 4828
     * same-texture blends and one index past the end, which is how the offset
     * was settled.
     *
     * <p>The weight comes from the blend direction bits. Each of the six bytes
     * is 0 or 1 and stands for one edge of the cell; the more edges are marked,
     * the more of the cell the second texture covers. That mapping is a visual
     * approximation - the retail engine uses these bits to pick a corner mask -
     * but it keeps a two-texture cell from looking like a hard cut, and it is
     * monotone in what the file actually stores.
     */
    std::vector<uint16_t> blend_tile;   // per cell, secondary tile value
    std::vector<uint8_t> blend_weight;  // per cell, 0..255
    /**
     * Per-cell BlendDirection as a 6-bit mask (bit i set when byte i == 1).
     * The retail enum has 12 named values: four single edges, four outer
     * corners and four "Except" inner corners. The renderer uses this to vary
     * the blend weight across a quad instead of a flat average.
     */
    std::vector<uint8_t> blend_dir;     // per cell, 0..63
    /** One line about the blend table, for the log. */
    std::string blend_note;
    /**
     * One line about where the textures came from: `tex 23/23 from
     * Terrain.big`, plus every name that only matched under a different one
     * (`Asphalt05=tmisc_asphalt05.tga(suffix)`) and every name that did not
     * match at all. A palette-filled texture is a hole in the ground, so the
     * count belongs in the log rather than in a screenshot someone has to
     * recognise.
     */
    std::string texture_note;

    /** One mission objective from the map's MissionObjectives chunk. */
    struct MissionObjective {
        std::string name;       // editor caption, e.g. "Objective 01 - ..."
        std::string title_key;  // CSF label for the shown title
        std::string desc_key;   // CSF label for the description
        uint32_t is_bonus = 0;  // u8 flag, 1 on bonus objectives
        uint32_t type = 0;      // u32, 0..4 (3 = hidden path, 4 = tutorial)
    };
    std::vector<MissionObjective> mission_objectives;
    /**
     * One trigger area polygon from the map's TriggerAreas chunk.
     *
     * <p>Layout reverse engineered in V120: u32 count, then per record
     * u16-len name, u16 pad (always 0), u32 unk (a descending id-like
     * counter, purpose unknown), u32 point count, pointCount * (x, y)
     * float pairs, u32 flag (0 on every record seen). Points are SAGE
     * world units, 10 per heightmap cell, so grid = value / 10.
     */
    struct TriggerArea {
        std::string name;
        uint32_t unk = 0;
        uint32_t flag = 0;
        std::vector<float> pts;  // x, y pairs in world units
    };
    std::vector<TriggerArea> trigger_areas;
    std::string error;
};

/**
 * Parse HeightMapData + BlendTileData from a packed .map and build a shaded
 * RGBA preview. If terrain_big is non-empty, real terrain TGA textures are
 * sampled for their average color; otherwise a category palette is used.
 *
 * <p>`extra_texture_archives` are searched *before* terrain_big, in the order
 * given. This is how a third-party map supplies its own ground textures: RA3
 * mods and custom maps ship them under Additional/Arts/Terrain inside their own
 * .big, and a texture in the map's archive must win over the retail one of the
 * same name. Without this the map still loads but every custom texture falls
 * back to a flat palette colour, which reads as a hole in the ground.
 */
TerrainData parse_terrain(const std::vector<uint8_t>& packed,
                          const std::string& terrain_big = std::string(),
                          const std::vector<std::string>& extra_texture_archives =
                              std::vector<std::string>());

/**
 * One condition or one action inside a script.
 *
 * <p>`type` is the map's own name for it, taken straight out of the CkMp name
 * table (`SET_FLAG`, `TEAM_DELETE`, `CONDITION_TRUE`, ...). No enum table is
 * involved, which is why the same code reads retail and third-party maps.
 *
 * <p>`on_false` marks the `ScriptActionFalse` flavour of an action: the
 * else-branch of the script. Conditions never set it.
 */
struct ScriptStep {
    std::string type;
    bool on_false = false;
};

/**
 * One node of a player's script tree: a group (children only) or a script
 * (conditions + actions, and possibly nested scripts).
 *
 * <p>Retail nests them: `Setup` holds `Setup - Difficulty`, which holds
 * `Setup - Difficulty - EASY`. The depth is kept rather than flattened because
 * the nesting is what makes the names readable.
 */
struct ScriptNode {
    std::string name;
    bool is_group = false;
    std::vector<ScriptStep> conditions;
    std::vector<ScriptStep> actions;
    std::vector<ScriptNode> children;
};

/** One player slot's tree. `PlayerScriptsList` holds one chunk per player. */
struct PlayerScripts {
    std::vector<ScriptNode> roots;
    uint32_t bytes = 0;      // tree size as stored, 0 for an empty slot
    uint32_t scripts = 0;    // script nodes at any depth
    uint32_t groups = 0;     // group nodes at any depth
    uint32_t conditions = 0;
    uint32_t actions = 0;
};

/**
 * Parse `PlayerScriptsList` into per-player trees.
 *
 * <p>Framing, read off cannes' 163924-byte payload and then checked on every
 * node of three maps:
 *
 *     payload = repeat( [u32 ScriptList][u16 ver][u32 size][tree] )
 *     node    = [u32 ScriptGroup|Script][u16 ver][u32 size][u16 nameLen]
 *               [ascii name][u16 childCount][children...][tail]
 *     block   = [u32 Condition|OrCondition|ScriptAction|ScriptActionFalse]
 *               [u16 ver][u32 size][u32 ?][u8 3][u8 typeIndex]...
 *
 * <p>`size` counts from the node's own start, so a node spans 10 + size bytes;
 * a handful of nodes store size without that prefix and are re-anchored on the
 * next header. Walking consumes the chunk to its last byte on cannes
 * (163924/163924), s01 (235599/235599) and a custom map (37184/37184), with
 * every action run ending exactly on its script's end.
 *
 * <p>The condition and action runs are *located* inside the body rather than
 * assumed: the body opens with a comment and five flag bytes, so the first
 * block that can be walked to the end is the real one.
 */
std::vector<PlayerScripts> parse_scripts(const std::vector<uint8_t>& packed);

/**
 * Flatten the trees into one tab-separated line per node, for the viewer.
 *
 * <pre>
 *   P  player  bytes  groups  scripts  conditions  actions
 *   G  depth   name
 *   S  depth   name
 *   C  depth   type          -- one condition
 *   A  depth   type  do|false -- one action
 * </pre>
 *
 * <p>Tabs and newlines cannot appear in a chunk name (they are ASCII printable
 * only), so the format is unambiguous without escaping. Pre-order, so a reader
 * can rebuild the tree with a depth stack.
 */
std::string script_lines(const std::vector<PlayerScripts>& players);

/** Lighting, water and default camera settings read from the map chunks. */
struct MapEnvironment {
    bool ok = false;
    // GlobalLighting: ambient RGB, diffuse RGB and a normalized sun direction.
    float ambient[3] = {0.6f, 0.6f, 0.6f};
    float diffuse[3] = {1.0f, 1.0f, 1.0f};
    float direction[3] = {0.5f, 0.4f, -0.75f};
    bool lighting_found = false;
    // GlobalWaterSettings
    bool water_enabled = false;
    float water_height = 0.0f;
    /**
     * The map describes its water with standing areas instead of the global
     * plane.
     *
     * <p>Cannes is the case that exposed this: GlobalWaterSettings says
     * enabled at height 200, but the heightmap tops out at 198.4, so honouring
     * the plane floods the entire island - every cell ends up underwater and
     * the ground reads as a flat blue-grey plate. The map does define water,
     * just locally: a StandingWaterAreas entry of type FXOceanRA3 plus four
     * StandingWaveAreas. Those maps want no global plane at all.
     */
    bool water_areal = false;
    int water_area_count = 0;

    /**
     * One water polygon, in map world coordinates.
     *
     * <p>Field layout, recovered from cannes' StandingWaterAreas and confirmed
     * by consuming the blob exactly: u32 id, u16-length name, float depth,
     * u8 flag, u16-length ripple bump texture, u16-length tex, u16-length
     * environment, u32 vertex count, then that many (x, z) float pairs, then
     * u32 surface height, u16-length type name, u16-length depth LUT.
     *
     * <p>The polygon is not closed: the last point is not a repeat of the
     * first. Coordinates are map world units (thousands per map), not cells.
     */
    struct WaterArea {
        float height = 0.0f;
        std::string type;
        std::vector<float> points;   // x0, z0, x1, z1, ...
    };
    std::vector<WaterArea> water_areas;
    // FogSettings: flag, u32 reserved, far distance, RGB colour.
    bool fog_enabled = false;
    float fog_far = 0.0f;
    float fog_color[3] = {0.5f, 0.5f, 0.5f};
    // NamedCameras (first entry)
    bool has_camera = false;
    float camera[3] = {0.0f, 0.0f, 0.0f};
    std::string camera_name;
    std::string error;
};

/** Parse GlobalLighting / GlobalWaterSettings / FogSettings / NamedCameras. */
MapEnvironment parse_environment(const std::vector<uint8_t>& packed);

/** One named chunk of the CkMp chunk stream, kept verbatim for inspection. */
struct MapChunk {
    std::string name;
    uint16_t version = 0;
    std::vector<uint8_t> data;
};

/** Every chunk of a packed .map in stream order. */
std::vector<MapChunk> map_chunks(const std::vector<uint8_t>& packed);

}  // namespace ra3
