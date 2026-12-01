# 地图环境数据（光照 / 水面 / 雾 / 默认相机）

RA3 `.map` 的 `CkMp` chunk 流里除了地形与对象，还带有决定画面基调的环境数据。
本文记录实测出来的字段布局，全部实现于 `native/src/map_file.cpp` 的
`parse_environment()`，并通过 `native_probe env <big> <entry>` 与 JNI
`nativeTerrainEnvironment()` 对外提供。

## GlobalLighting v11

```
u32   flag                     // 零售数据均为 1
Light lights[]                 // 每条记录 56 字节
```

每条 `Light` 记录前 9 个 float 依次是：

| 偏移 | 内容 |
| --- | --- |
| +0  | ambient R,G,B |
| +12 | diffuse R,G,B |
| +24 | 太阳方向 X,Y,Z（已归一化，可直接作为光照向量）|

第 12 个 float 起是该记录剩余字段，未参与当前渲染。

实测样例：

| 地图 | ambient | diffuse | 方向 |
| --- | --- | --- | --- |
| tutorial_controls_smith | 0.59 / 0.59 / 0.59 | 1.25 / 1.21 / 1.04 | 0.668 / 0.326 / -0.669 |
| map_mp_2_feasel1 | 0.30 / 0.30 / 0.30 | 1.60 / 1.27 / 1.10 | 0.866 / 0.000 / -0.500 |
| camp_a01_brightonbeach_smith | 0.141 / 0.133 / 0.125 | 1.247 / 1.208 / 1.043 | -0.629 / 0.349 / -0.695 |

三个方向向量的模长都等于 1.0，可直接验证归一化假设。

## GlobalWaterSettings v1

```
u32   enabled      // 1
float waterHeight  // 200.0（全部实测地图一致，即海平面高度）
```

## FogSettings v1

```
u32   enabled      // 0，零售地图默认关闭
u32   reserved
float far          // 1000.0
float colorR,G,B   // 0.5 / 0.5 / 0.5
```

## NamedCameras v2

```
u32   count
per camera:
  float x, y, z
  u16   nameLength
  char  name[nameLength]
  float q[6]               // 朝向/视场等，当前未使用
```

tutorial 地图给出 `Final Camera 2 @ (818.8, 2083.3, 0)`，数量级与世界坐标一致
（地图 235×310 格，约 2350×3100 世界单位），可直接作为初始相机位置。

## JNI 返回约定

`nativeTerrainEnvironment(mapBig, mapName)` 返回 `float[13]`：

```
[0..2]  ambient rgb
[3..5]  diffuse rgb
[6..8]  太阳方向 xyz（已归一化）
[9]     水面开关（0/1）
[10]    水面高度
[11]    雾开关（0/1）
[12]    雾远端距离
```

## 验证

```
native/native_probe.exe env ".../MapsTutorial.big" \
  'data\maps\official\tutorial_controls_smith\tutorial_controls_smith.map'

env lighting=1 ambient=0.59,0.59,0.59 diffuse=1.25,1.21,1.04 dir=0.667934,0.325773,-0.669131
    water=1 height=200 fog=0 far=1000 camera=1 @(818.798,2083.29,0) name="Final Camera 2"
```

设备端 `logcat -s ra3port` 可见 `env=13`，渲染器随即使用这组参数做 Lambert 着色。
