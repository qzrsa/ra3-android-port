import io, re

path = 'native/src/map_file.cpp'
src = io.open(path, encoding='utf-8').read()

start_marker = '        // Build a 64px-per-cell atlas:'
end_marker = '        const float span = static_cast<float>(out.max_elevation - out.min_elevation);'
i = src.index(start_marker)
j = src.index(end_marker)

new_block = '''        // RA3 v27 blend tiles index a per-texture grid of 8x8 sub-tiles: every
        // texture contributes 64 cells of 32x32 px, and the tile value is
        // textureIndex * 64 + subCell (0..1151 for 18 textures). Four 256px
        // textures are packed per atlas row; the height is padded to a power of
        // two so GLES2 can build mipmaps.
        constexpr uint32_t tex_size = 256;
        constexpr uint32_t sub_size = 32;
        constexpr uint32_t subs_per_row = tex_size / sub_size;               // 8
        constexpr uint32_t cells_per_texture = subs_per_row * subs_per_row;  // 64
        constexpr uint32_t textures_per_row = 4;
        const uint32_t texture_count_total =
            static_cast<uint32_t>(out.texture_names.size());
        out.atlas_width = textures_per_row * tex_size;
        const uint32_t tex_rows =
            (texture_count_total + textures_per_row - 1) / textures_per_row;
        uint32_t padded_height = tex_size;
        while (padded_height < tex_rows * tex_size) padded_height <<= 1;
        out.atlas_height = padded_height;
        out.atlas.assign(static_cast<size_t>(out.atlas_width) * out.atlas_height * 4, 0);

        std::vector<std::array<uint8_t, 3>> colors;
        colors.reserve(out.texture_names.size());
        std::unique_ptr<BigArchive> terrain;
        if (!terrain_big.empty()) {
            try { terrain.reset(new BigArchive(terrain_big)); }
            catch (const std::exception&) { terrain.reset(); }
        }
        const size_t atlas_row_bytes = static_cast<size_t>(out.atlas_width) * 4;
        for (size_t i = 0; i < out.texture_names.size(); ++i) {
            const auto& name = out.texture_names[i];
            std::array<uint8_t, 3> color = palette_color(name);
            std::vector<uint8_t> pixels;
            if (terrain) {
                if (const BigEntry* e = find_terrain_tga(*terrain, name)) {
                    try {
                        pixels = decode_texture(terrain->read(*e));
                        if (pixels.size() != tex_size * tex_size * 4u) pixels.clear();
                    } catch (const std::exception&) {
                        pixels.clear();
                    }
                }
            }
            if (!pixels.empty()) {
                const auto sampled = average_rgba(pixels);
                if (sampled[0] || sampled[1] || sampled[2]) color = sampled;
            }
            colors.push_back(color);

            const uint32_t col = static_cast<uint32_t>(i) % textures_per_row;
            const uint32_t row = static_cast<uint32_t>(i) / textures_per_row;
            for (uint32_t y = 0; y < tex_size; ++y) {
                uint8_t* dst = out.atlas.data() +
                               (static_cast<size_t>(row) * tex_size + y) * atlas_row_bytes +
                               static_cast<size_t>(col) * tex_size * 4;
                if (pixels.empty()) {
                    for (uint32_t x = 0; x < tex_size; ++x) {
                        dst[x * 4 + 0] = color[0];
                        dst[x * 4 + 1] = color[1];
                        dst[x * 4 + 2] = color[2];
                        dst[x * 4 + 3] = 255;
                    }
                } else {
                    std::memcpy(dst, pixels.data() + static_cast<size_t>(y) * tex_size * 4,
                                tex_size * 4);
                }
            }
        }

        // Expose the top-left UV of every tile value so the renderer can map a
        // blend tile straight onto its 32x32 atlas sub-tile.
        out.tile_u.assign(static_cast<size_t>(texture_count_total) * cells_per_texture, 0.0f);
        out.tile_v.assign(static_cast<size_t>(texture_count_total) * cells_per_texture, 0.0f);
        for (uint32_t t = 0; t < texture_count_total; ++t) {
            const uint32_t col = t % textures_per_row;
            const uint32_t row = t / textures_per_row;
            for (uint32_t s = 0; s < cells_per_texture; ++s) {
                const float px = static_cast<float>(col * tex_size +
                                                    (s % subs_per_row) * sub_size);
                const float py = static_cast<float>(row * tex_size +
                                                    (s / subs_per_row) * sub_size);
                out.tile_u[t * cells_per_texture + s] = px / out.atlas_width;
                out.tile_v[t * cells_per_texture + s] = py / out.atlas_height;
            }
        }

'''

src = src[:i] + new_block + src[j:]

# Preview colour lookup must use the texture index, not the raw tile value.
old_preview = '''                const auto& base = colors.empty()
                                       ? palette_color("unknown")
                                       : colors[std::min<size_t>(tile, colors.size() - 1)];'''
new_preview = '''                const size_t texture_index =
                    colors.empty() ? 0 : std::min<size_t>(tile / 64, colors.size() - 1);
                const auto& base = colors.empty() ? palette_color("unknown")
                                                  : colors[texture_index];'''
if old_preview in src:
    src = src.replace(old_preview, new_preview)
else:
    raise SystemExit('preview block not found')

io.open(path, 'w', encoding='utf-8').write(src)
print('patched map_file.cpp')
