# RA3 地图文件格式（阶段性）

## 外层：双重 RefPack

`.map` 条目在 BIG 中是**双层 RefPack 压缩**：

1. 条目整体是一个 `10 FB` RefPack 流，解压后得到外层容器。
2. 外层容器头：`EAR\0`（4 字节）+ u32 LE（内层解压长度），偏移 8 开始是第二个 `10 FB` RefPack 流。
3. 第二次解压得到真实地图数据，开头是 `CkMp` chunk 流。

以 `tutorial_controls_smith.map` 为例：

| 层 | 字节数 |
| --- | --- |
| BIG 条目（压缩） | 120,779 |
| 外层解压（EAR 容器） | 131,111 |
| 内层解压（CkMp 地图） | 1,369,786 |

## 内层 CkMp chunk 头

头 4 字节 `CkMp`，之后是重复的字段描述：

```
[u32 LE chunk-id][u8 name-length][ASCII name bytes]
```

字段包括 `WaypointsList`、`CameraAnimationList`、`NamedCameras`、`EnvironmentData`、
`PostEffectsChunk`、`GlobalLighting`、`StandingWaveAreas`、`RiverAreas`、
`StandingWaterAreas`、`MissionObjectives`、`BlendTileData`、`HeightMapData`、
`AssetList` 等。

`AssetList` 后有地图参数字段：偏移 `+19` 的 u32 是地图尺寸 A，`+23` 的 u32 是尺寸 B。

## 实测地图参数

| 地图 | 尺寸 A | 尺寸 B | chunk 数 |
| --- | --- | --- | --- |
| `tutorial_controls_smith` | 988 | 123 | 164 |
| `map_mp_2_black1b` | 852 | 106 | 75 |
| `camp_a01_brightonbeach_smith` | 1836 | 229 | 246 |

尺寸 A 与内层数据量呈正相关，判定为主要地图尺度参数；尺寸 B 可能是高度/层数。
二者的精确几何语义仍在逆向中——本阶段只确认了容器结构、字段与尺寸值。

## 工具与验证

- `native/native_probe.exe map <big> <entry-name>`：解析并打印上述字段。
- JNI：`nativeMapInfo(path, name)`；App 按钮 9「原生地图解析（双层RefPack）」。
- 手机 logcat（192.168.11.111:5555）与 PC 工具输出一致：

```
native map: native map EAR/CkMp packed=120779 outer=131111 inner=1369786 size=988x123 chunks=164 first=WaypointsList
```

## 下一步

从 `CkMp` chunk 中定位高度图与混合贴图数据的实际负载（当前头里 `BlendTileData`/`HeightMapData` 是 ID 引用，不是数据本体），再把地形网格交给 GLES 渲染。
