# W3DHierarchy：骨骼层级与绑定姿态

`static.bin` 里除了 `W3DMesh`（1,554 条）和 `Texture`（1,001 条），还有三样此前
被漏掉的东西：

| 类型 | 条数 | 作用 |
| --- | --- | --- |
| `W3DAnimation` | **1,572** | 关键帧动画 |
| `W3DContainer` | 577 | 模型容器（一组具名子对象） |
| **`W3DHierarchy`** | **559** | **骨骼层级 + 绑定姿态** |
| `W3DCollisionBox` | 566 | 碰撞盒 |
| `GameObject` | 505 | 对象类型定义 |

> 早期结论「gameobject 定义在零售包里确实不存在」是错的：它们不在 `.xml` 里，
> 而是 `static.bin` 的记录。`GameObject:AlliedAirfield` 有 90,580 字节。

骨骼是动画的前提，本文只讲 `W3DHierarchy`。

## 1. 记录名与配对

```
W3DHierarchy:ABAIRFIELD_BLD_SKL   2,812 字节   ← 骨骼
W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN 1,187,300  ← 蒙皮网格
W3DContainer:ABAIRFIELD_BLD_SKN     88 字节   ← 把网格和子对象收在一起
W3DAnimation:ABAIRFIELD_BLD_BLD   5,152 字节  ← 动画
```

`_SKL` 是骨架、`_SKN` 是蒙皮网格，两者靠名字配对。注意命名不是一条公式：
机构、防御塔这类是 `SBBARRACKS_SKN` + `SBBARRACKS_SKL`（去掉 `_SKN` 再加
`_SKL`），机场则多一层 `ABAIRFIELD_BLD_SKN` + `ABAIRFIELD_BLD_SKL`。打包器按
「原样 + `_skl`」「`_skn`→`_skl`」「去后缀 + `_skl`」三种写法依次试探，
18 个类型里 17 个能配上（剩下那个是本来就没有骨架的静态网格）。

## 2. 布局：12 字节头 + 每骨骼 100 字节

`W3DHierarchy:ABAIRFIELD_BLD_SKL`（2,812 字节）：

```
+0   uint32  version      = 0
+4   uint32  bone_count   = 28
+8   uint32  header_size  = 12

header_size + bone_count * 100 == payload_size     ← 928 + 12*100 的精确对账
```

单骨骼 100 字节：

| 偏移 | 类型 | 含义 |
| --- | --- | --- |
| +0 | uint32 | 骨骼 id 哈希（和 `stringhashes.xml` 同一套） |
| +4 | int32 | 父骨骼下标，`0xFFFFFFFF` = 根 |
| +8 | float3 | **pivot**，相对父的平移 |
| +20 | float4 | **四元数** (x, y, z, w)，相对父的旋转 |
| +36 | float[16] | **4×4 矩阵**，行主序 |

矩阵的第四行恒为 `0,0,0,0`，前三行只含缩放与旋转、**不含平移**（平移在 `pivot`）。
实测大部分骨骼是 `1.25 × 单位矩阵`，个别是 1.0。

## 3. 实测：28 骨骼、单根、树形

```
version=0 bones=28 payload=2812
  [0]  id=0xcef3087b  parent=-1  pivot=(0.000, 0.000, 0.000)        quat=(0,0,0,1)
  [1]  id=0xd7c41e8a  parent=0   pivot=(23.672, 51.306, 5.352)      quat=(0,0,-0.7071,0.7071)
  [2]  id=0x1d36d766  parent=0   pivot=(23.654, -51.256, 5.352)     quat=(0,0,0.7071,0.7071)
  [3]  id=0x5e7f3d4b  parent=0   pivot=(-36.136, -50.809, 5.352)    quat=(0,0,0.7071,0.7071)
  [4]  id=0xf665cad5  parent=0   pivot=(-36.164, 51.290, 5.352)     quat=(0,0,-0.7071,0.7071)
  [5]  id=0x9a7874e4  parent=0   pivot=(53.873, 0.071, 0.272)
  [9]  id=0x1d9e7903  parent=0   pivot=(-46.872, 0.242, 0.118)
  [10] id=0x19aef162  parent=9   pivot=(-0.000, 0.000, 40.786)
  [11] id=0x187be03b  parent=10  pivot=(-2.400, -0.070, 25.792)
  ...
rest world bbox (-50.62, -98.70, 0.00) .. (53.99, 99.11, 91.40)
```

全部 28 个四元数都是单位长度（误差 < 1e-3），根唯一且是第一根，所有父下标都
指向更小的下标 —— 一次前向遍历就能算出全部世界变换。

形状和机场对得上：`[1..4]` 是四角塔（y ±51），`[9→10→11]` 是一条竖直链，
世界 z 到 **91.40** 的中央高塔；`[12..27]` 是四组左右对称的地面结构。
见 `docs/hierarchy-airfield.png`（俯视 + 侧视）。

## 4. 世界变换怎么算

```
local[k]  = translate(pivot) * rotate(quat)
world[k]  = (k 是根) ? local[k] : world[parent] * local[k]
```

**矩阵里的 1.25 不是骨骼缩放，不能进链。** 23 根骨骼的 4x4 是 `1.25 × I`，另外
5 根是 `1.0 × I`；先按缩放做过一版，结果最深的子骨骼（3 层）把 pivot 偏移放大到
1.56 倍、4 层到 1.95 倍，零件之间裂开几十个单位。去掉之后装配结果立刻对：
`SBBARRACKS` 烘焙后的包围盒与 `W3DMesh` 头里的 `header_bbox` **逐位相同**
`(-43.049,-43.770,-0.051)..(49.853,44.907,76.618)`，`SBTECHSTRUCTURE` 同样相同
（只差 z 下界 1.18）。

## 5. 顶点空间：已解开（V12 烘焙 + V13 骨骼表）

结论：**带 `i0/w0` 的网格，顶点在骨骼局部空间，装配用 `world[骨骼表[i0]]`。**
`world[k] = parent_world × T(pivot) × R(quat)`，矩阵里的 1.25 不进链（V12）。

三条独立证据：

1. **`w0` 全是 `(255,0,0,0)`**。9,624 个顶点没有一个混合权重，建筑是纯刚体，
   每个零件只跟一根骨骼走。
2. **按 `i0` 分组后，每组都是紧凑的局部几何**。9 组墙块的局部包围盒同为
   `(-25.9,-5.6,-0.1)..(25.9,5.6,30.1)`，是同一个墙模块在不同骨骼下的副本；
   若顶点在模型空间，这些组不可能都挤在原点附近。
3. **落地判据**。烘焙后 z 下界落到 0 附近，未烘焙时是 −20 ~ −38（整栋楼陷进地里）：

   | 模型 | `i0/w0` | 未烘焙 z 下界 | 烘焙后 z 下界 |
   |---|---|---|---|
   | `SBBARRACKS_SKN` | 有 | −38.33 | **−0.05** |
   | `SBTECHSTRUCTURE_SKN` | 有 | −1.19 | **−0.01** |
   | `ABAIRFIELD_BLD_SKN` | 有 | −25.61 | **−0.03** |
   | `SBPOWERPLANT_SKN` | 无 | −22.77 | 靠 baseline 落地 |
   | `JBBARRACKS_SKN` | 无 | −30.45 | 靠 baseline 落地 |

   `docs/model-bake-compare.png` 是同一栋兵营烘焙前后的对照：左边斜躺、零件互相
   穿插，右边是两座并排的正经营房。

**没有 `i0/w0` 的网格不需要烘焙**：顶点已在模型空间，只有整体偏移，减 z 下界
（JNI 里的 `baseline`）即可落地。它们也不参与动画。

**`header_bbox` 只在蒙皮网格上可靠**：`SBBARRACKS`、`SBTECHSTRUCTURE`、
`ABAIRFIELD_BLD_SKN` 装配后与它逐位相同；`SBPOWERPLANT`（刚性）的 `header_bbox`
却是另一个范围。判对错要看「脚是否在 z=0」。

**V13 补的最后一层：网格自带骨骼表。** `i0` 不是骨架下标，而是网格尾部那张
u16 表的下标（见 `docs/W3D_MESH_FORMAT.md` §7.1）。机场的表是 `0,5,6,…,27`，
故意跳过骨骼 1~4——那四根是带 ±90° 偏航的四角楼。把 `i0` 当骨架下标，十字
停机坪会挂到第 4 根骨骼上转 −90°，整座机场甩到 x = −106。走表之后：

```
assembly  (-59.684,-89.514,-0.033)..(59.832,89.514,90.163)
header    (-59.684,-89.514,-0.033)..(59.832,89.514,90.163)   ← 逐位相同
```

`docs/airfield-bone-table.png` 是三栏对照：原始顶点（一块平十字）、直接用 `i0`
（碎片错位）、走骨骼表（完整的 2×2 机库 + 塔台 + 围墙）。


## 6. 复现

```bash
# 提取载荷
native_probe payload <static.big> data/static.manifest data/static.bin \
    W3DHierarchy:ABAIRFIELD_BLD_SKL hier.raw
native_probe payload <static.big> data/static.manifest data/static.bin \
    W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN mesh.raw

# 骨架线段 OBJ
native_probe hier hier.raw skeleton.obj

# 烘焙静止姿态，打印 rest/header 两个包围盒
native_probe skinmesh mesh.raw hier.raw posed.obj
```

`native/include/w3dhierarchy.hpp` 提供 `parse_w3d_hierarchy()`、
`inverse_bind_matrix()`（按需取逆）、`bake_rest_pose()`（把蒙皮网格装配到模型
空间）与 `write_hierarchy_obj()`。
