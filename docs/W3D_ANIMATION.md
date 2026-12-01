# W3DAnimation：关键帧记录的头部与块表（第一遍）

`static.bin` 里 `W3DAnimation` 有 **1,572** 条，是建筑开门、炮塔转向、单位待机
动作的来源。本文只记录**已经对账验过的部分**，没验的一律标「未解」。

探针：`native_probe anim <payload.raw>`。

## 1. 头部（24 字节）

```
+0   u32 version = 0
+4   u32 ?        = 1        两条样本都是 1
+8   u32 frames   = 41 / 45  逐条变化
+12  u32 ?        = 30        两条样本都是 30，疑似该动画对应骨架的骨骼数
+16  u32 animated = 4 / 24    后面块表的条目数，实测严格等于它
+20  u32 ?        = 24        两条样本都是 24，疑似帧率
+24  u32[animated]            每个动画块的**绝对**偏移（升序）
```

`+16` 是硬结论：`JUSCOUTINFANTRY_AIDA`（1,000 字节）为 4，块表正好 4 条、
首条偏移 40、表尾 40；`ABAIRFIELD_BLD_BLD`（5,152 字节）为 24，块表 24 条、
表尾 120 = 首条偏移。

## 2. 块

每个块从 4 字节 tag 开始，实测两种 tag：

| tag | 含义 | 样本 |
| --- | --- | --- |
| `0x60d8cf69` | **标量通道**（已对账） | 两条记录的首块 |
| `0x77f97305` | 另一种通道，字段顺序未解 | 其余块 |

标量通道块（tag `0x60d8cf69`）布局：

```
+0   u32 tag = 0x60d8cf69
+4   u32 ?        = 1 / 2
+8   u32 ?        = keys
+12  u32 ?
+16  u32 ?
+20  u32 u16_count
+24  u32 u16_off      块内绝对偏移
+28  u32 f32_count    与 u16_count 相等
+32  u32 f32_off      块内绝对偏移
    ... f32 关键帧 ...
    ... u16 关键帧 ...
```

对账：`f32_off + f32_count*4 == 块尾` 且 `u16_off + u16_count*2 == 块尾`，
**两个数据区把块填得一个字节不剩**（`38*4 + 38*2 = 228`，块长 264 = 36 字节头 +
228；`36*4 + 36*2 = 216`，块长 252 = 36 + 216）。

关键帧本身是裸 float，值域像弧度：

```
JUSCOUTINFANTRY_AIDA 首块 38 帧：
0.000 0.083 0.308 0.639 1.041 1.479 1.917 2.319 2.650 2.875
2.875 2.650 2.319 1.917 1.479 1.041 0.639 0.308 0.083 0.083 ...
```

一个平滑往返到 2.875 rad（≈165°）再回来 —— 典型的往复摆动通道。u16 那一段在这些
样本里全 0，作用未知（可能是每帧标志位或 LOD）。

## 3. `0x77f97305` 的头部（已对账）

头部 60 字节，全部样本吻合：

```
+0   u32 tag    = 0x77f97305
+4   u32        = 3            版本
+8   u32  NumFrames            帧数，向上取整到 16 的倍数
+12  u32  VectorLen = 4        分量数（四元数）
+16  u32  Pivot                骨骼下标
+20  f32  Scale                量化步长基数
+24  u32        = 4
+28  u32  base_off   基准区绝对偏移，恒等于 block + 44
+32  u32  bits  = 4 / 8        增量位宽（8 位：17 字节/分量）
+36  u32  stream_bytes = 68 * NumFrames / 16
+40  u32  stream_off  压缩区绝对偏移，恒等于 block + 60
+44  f32[4] 初始四元数（增量从这里开始积分）
```

对账（两条记录、44 个块全过）：

```
base_off   = block + 44
stream_off = base_off + 16
stream_off + stream_bytes = block_end
stream_bytes = 68 * NumFrames / 16
```

基准区是 16 字节、一个 float4。`SBAIRFIELD_DOOR_OPN` 里解出来是
`(0, 0, 0, 1.0)`，即单位四元数；`ABAIRFIELD_BLD_BLD` 里是
`(-0.7071, 0, 0, 0.7071)`，即绕 X 轴 −90°。**所以这是四元数通道。**

## 4. 压缩区编码（已解，V15）

### 4.1 从引擎里读出来的解压循环

tag 的工厂在 `0x9b51f0`，按 `+0x20`（也就是上面的 `bits`）分派：

| bits | 对象大小 | vtable | 构造 |
|---|---|---|---|
| 4 | 0x38 | `0xc6bce0` | `0x9b2250` |
| 8 | 0x38 | `0xc6bcf4` | `0x9b2300` |

8 位 vtable 的第 4 项 `0x9a5810` 是逐帧求值函数，其内层循环 `0x9a0420`
就是反量化器：

```
movzx eax, byte ptr [ebx]              ; packet[0] = 滤波下标
movss xmm0, [eax*4 + 0xcb8840]         ; filtertable[index]
mulss xmm0, [esi + 0x14]               ; * Scale
mulss xmm0, xmm1                       ; * 0.0625   ([0xc0a134])
movsx ebp, byte ptr [ebx + eax + 1]    ; 有符号 8 位增量
mulss xmm2, xmm0
addss xmm2, [esp + edx*4 + 0x14]       ; 累加
add ebx, 0x11                          ; 下一个分量：+17 字节
```

于是每个分量独立积分：

```
value(frame) += delta * filtertable[index] * Scale * 0.0625
```

四个分量共用 68 字节的包步长，第 c 个分量从 `packet*68 + c*17` 开始。

### 4.2 滤波表

表由 `0x99bda0` 惰性生成到 `0xcb8840`：前 16 项是 1e-8 … 1e7 的幂次，
其后 240 项是

```
filtertable[16 + i] = 1 - sin(radians(0.375 * i))
```

即 Westwood 的 `1 - sin(90° * i / 240)` 斜坡。生成常数在 `0xcb8d48`
（0.01745329238 = π/180）与 `0xc0ade4`（0.375）。

### 4.3 那个 0.0625

`0xc0a134 = 0.0625` 是整条链上唯一一个不能从数据结构推出来、只能从代码里读的
常量。缺了它，任何通道都会在一个包之内飞离单位球面 —— 这正是 V14 反复对不上的
原因：增量形状完全正确，只是整体被放大了 16 倍。

### 4.4 验证

`tools/anim_decode.py` 是这一节的参考实现，`native_probe animdec` 走同一套算术。
判据是「单位四元数」和「物理上说得通的转角」：

| 样本 | 通道 | 最大模长偏差 | 转角 |
|---|---|---|---|
| `SBAIRFIELD_DOOR_OPN` | 18 | 4e-5 | 44.6° / 62.0° / 69.8° / 134.7° |
| `ABAIRFIELD_BLD_BLD` | 10 | 4e-5 | 全部恰好 **90.0°** |
| `ABCONYARD_SKN` 待机 | 3 | 1e-4 | 739°（雷达持续旋转） |

同盟机场那些部件正好各转 90° —— 这是格式正确最硬的旁证。

## 5. 还没解

- 4 位变体（`bits = 4`，vtable `0xc6bce0`）在零售数据里没有遇到，未验证。
- 帧号与时间的对应：头部 24 fps 是候选，没有和关键帧数量对齐验证过。
- 块 tag 与骨骼的对应：`0x60d8cf69`（未压缩关键帧通道）与 `0x77f97305`
  在两条记录里**首块 tag 完全相同**，所以它不像骨骼名哈希，更像通道类型。
- 与 `W3DHierarchy` 的骨骼下标如何对应（块表顺序 = 骨骼顺序？未验证）。

## 6. 代码位置

| 位置 | 作用 |
|---|---|
| `native/include/w3danim.hpp` | `W3dAnimChannel` / `W3dAnimation`，`parse_animation` / `decode_channel` |
| `native/src/w3danim.cpp` | 上面这套算术的原生实现，已接入 `CMakeLists.txt` |
| `tools/anim_decode.py` | Python 参考实现，跑得动、能验证，`--emit` 出 `RA3Q` 轨道 |
| `native_probe animdec` | 逐帧打印四元数与模长，用来比对原生实现 |
| `native_probe animplay` | 按帧摆姿势：`animplay <mesh> <hier> <anim> <outprefix> [帧…]`，每帧一个 OBJ |
| `w3dhierarchy.hpp` | `animated_world()` 合成动画世界矩阵，`bake_pose()` 用给定世界矩阵蒙皮 |

三处实现的是同一套算术，改一处必须同步另外两处。

### 6.1 设备实测（192.168.11.111:5555，arm64）

```
$ np animplay abairfield_mesh.raw th.raw anim_bld.raw out/a 0 12 24 47
anim frames=45 fps=24 channels=10 bones=28
frame  0 driven=10 baked=9747 ...
frame 12 driven=10 baked=9747 ...
frame 24 driven=10 baked=9747 bbox y_min -89.08
frame 47 driven=10 baked=9747 bbox z_min -25.52
```

拿回四帧 OBJ 逐顶点比对：

| 帧 | 位移顶点数 | 最大位移 |
|---|---|---|
| 12 | 0 | 0.000 |
| 24 | 3,426 | 35.899 |
| 47 | 4,355 | 59.238 |

前 12 帧静止、之后部件转满 90°，与解码出来的转角完全对得上。动画播放可以接了。

## 7. 运行时播放（V16）

上一节的 `animplay` 是离线烘焙，一帧一个 OBJ。要把动画放进真正的渲染循环，
还需要三块：可复用的模型缓存、一条把姿态写进顶点缓冲的接口、以及渲染端的时钟。

### 7.1 `w3dskin`：一个模型 = 网格 + 骨架 + N 条片段

```cpp
ra3::W3dSkinnedModel model;
ra3::build_skinned_model(mesh_blob, hier_blob, clip_payloads, clip_names, model);

std::vector<float> frame;                        // 8 floats per vertex, Y-up
int idle = ra3::idle_clip(model);                // 挑一条循环片段
ra3::skin_frame(model, idle, 24, frame);         // 任意片段、任意顺序、任意帧
```

- `bind` 保存骨骼空间的原始顶点，所以任何一帧都能独立求值，不必顺序推进。
- 每条片段的通道在构建时一次性解码进 `clips[c].tracks[bone]`，播放时只剩乘加。
- `baseline` 与 JNI 的静态路径同源（静止姿态的最低点），两边的 Y 轴合同一致。
- `skin_into` 的输出布局与 `nativeModelPackMesh` 完全相同（`px py pz nx ny nz u v`），
  因此渲染端不需要区分「静止顶点」和「动画顶点」。
- `W3dClip::is_build()` 只做名字匹配（含 `_BLD` 即建造段），策略留在上层。

### 7.2 模型包 v5：每条目一张片段表

RA3MPK02 → 03 加了动画 blob，04 补一个片段名，05 把这一栏扩成数组：

```
magic "RA3MPK05"
u32 count
per entry: u16 type_len, type[], u32 mesh, u32 tex, u32 hier, u16 clip_count,
           then per clip: u32 anim_size, u16 name_len, name[]
then blobs back to back: mesh, tex, hier, anim...
```

注意 v5 的头是 **12 字节**（`u16 len + type + mesh + tex + hier`，没有 v4 那个 `anim` 槽），
后面紧跟 `u16 clip_count`，再是片段表。按 v4 的 16 字节推进会把整张表读错位——
这是 `anim_pack.py` 与 `ra3_jni.cpp` 都踩过的坑。

片段名不是装饰：运行时靠它判断循环策略与切换顺序。命名规则来自 `static.bin` 的记录后缀，
形如 `<stem>_<动作两字母><变体字母>`：

| 后缀 | 含义 | 循环 | 用在 |
|---|---|---|---|
| `_bld_bld` / `_bld` | 建造 | 播一次，切到 idle | 建筑 |
| `_idla` / `_idlb` | 待机 | 循环 | 建筑、载具 |
| `_bida` / `_aida` | 待机（带姿态前缀） | 循环 | 步兵 |
| `_mova` / `_movb` | 行驶 | 循环 | 载具 |
| `_runa` / `_wlka` | 跑、走 | 循环 | 步兵 |
| `_atka` / `_atkb` | 攻击 | 播一次 | 步兵、载具 |
| `_opn` / `_dooropen` | 门、闸 | 循环 | 建筑、运兵载具 |
| `_gag` | 附加摆动 | 循环 | 建筑 |

步兵把姿态前缀写进名字（`_BIDA` = B + ID + A），载具不写（`_IDLA`），所以两套拼法
都列进候选表，先命中者胜。`tools/anim_pack.py` 与 `native_probe modelpack` 的候选顺序
必须一致。

`tools/anim_pack.py` 能在不重建整包的前提下，把一个旧包按网格内容
（`blake2b(mesh[:128])`）回溯到 `static.bin` 的记录名，再按上表挂上全部可用片段。
36 个条目里 34 个认出了网格，合计 65 条片段（其中 31 条在运行时真正可播，见 7.5）。

### 7.3 JNI 与渲染端

| 接口 | 作用 |
|---|---|
| `nativeModelPackHasAnim(pack, i)` | 只读表头，判断条目有没有片段 |
| `nativeModelPackPrepare(pack)` | 解码全部带动画的条目，**在工作线程调用** |
| `nativeModelPackClips(pack, i)` | 片段数 |
| `nativeModelPackClipInfo(pack, i, c)` | `{frames, fps, loop}` |
| `nativeModelPackSkin(pack, i, c, frame, dst)` | 把姿态直接写进 DirectByteBuffer |

包数据在 JNI 侧常驻（`PackData` + 偏移量寻址）。早期版本返回指向栈上
`std::vector` 的指针，函数一返回就悬垂，只是恰好没炸；v5 一并修掉了。

`ModelPass` 的播放状态机：

1. 每个条目挑一条起始片段——优先 `_BLD`，没有就 `_IDLA`；
2. 每帧用同一个墙钟算 `frame = elapsed * fps`，只在整数帧变化时调一次 `nativeModelPackSkin`；
3. build 片段跑到末帧且不循环 → 自动切到 `idleClip()`（同样优先 `_IDLA`，退而求其次取第一个循环片段），并打一行日志；
4. 写入的就是绘制要读的那块直接内存，**没有额外的上传步骤**，顶点属性指针照旧指向这个 `FloatBuffer`。

设备实测（地图场景，26 个动画建筑同时播）：

```
animated model 17 clips=2 start=JBPOWERPLANT_BLD frames=101
model 17 JBPOWERPLANT_BLD done -> JBPOWERPLANT_IDLA
animated model 35 clips=2 start=ABWARFACTORY_BLD frames=61
model 35 ABWARFACTORY_BLD done -> ABWARFACTORY_GAG
frame 16.7 ms (60 fps) animated=26 skin=153 us skinned=3150
```

`skin=153 us` 是**一次** `nativeModelPackSkin` 的耗时，`skinned=3150` 是本轮累计
被蒙皮的模型次数。60 fps 下 26 个模型全部保住满帧。

机场建造段的画面差异（4 个模型摆在地图中心）：

| 时刻 | 与首帧的差异 |
|---|---|
| +0.9 s | 28,877 个采样像素变化（机库顶盖升起） |
| +2.3 s | 19 个采样像素变化（已停在末帧） |

![airfield construction](anim-airfield-build.png)

左：建造动画早期，四座机库顶还是平铺的盖板；右：末帧，顶盖升起成拱。
「只播一次」的策略生效：第二张之后再截图，画面不再变化。

日本电厂切片的差异更细，可以用来看 build → idle 的接缝：

| 阶段对 | 变化像素 |
|---|---|
| build → idle | 559 |
| idle → idle（相隔 1.4 s） | 47 |

### 7.4 单位：把移动片段接成走路

单位与建筑走同一条管线，区别在片段：载具待机 `_IDLA`、行驶 `_MOVA`；步兵待机
`_BIDA`、跑 `_RUNA`、攻击 `_ATKA`。谁是单位不需要外部标记——**带移动片段的条目
就是单位**：

```java
if (modelPass.hasMoveClip(model)) { /* 可以移动 */ }
```

`ModelPass` 不去问「这个实例动没动」，而是每帧比对实例位置：位移超过 1e-6 就把
该模型切到移动片段，停下再切回待机。动画因此跟着几何走，而不是反过来。

`TerrainRenderer` 用一条演示用的巡逻航线驱动它：每个能移动的实例绕出生点走半径
0.045（地图跨 −1..1）的小圈，角速度 0.5 rad/s，朝向取圆的切线，起点按黄金角错开。
这不是寻路，只是让移动片段在设备上可判读——半径或朝向错了，脚和地面会立刻打滑。

![vehicle patrol](unit-patrol.png)

两次相隔 1 秒的截图：同盟国多用途步兵战车沿圈走了一段，朝向跟着切线转。

### 7.5 角色骨架的片段被拒收（V17）

修好骨骼表对齐（见 `W3D_MESH_FORMAT.md` 7.2）之后，步兵的**静止姿态**正常了，但一
播片段又塌成一团。把片段逐通道拆开量转角，问题一目了然：

```
SUANTIVEHICLEINFANTRY_BIDA   17 通道，其中 3 条首末帧都是 180°
SUANTIVEHICLEINFANTRY_AIDA   25 通道，1 条恒 180°
ABAIRFIELD_BLD_BLD           10 通道，最大 90°→0°（转开顶盖）
AUANTIVEHICLEVEHICLETECH3_IDLA  5 通道，360°（= 单位四元数，等于没转）
```

「整条片段里恒定 180°」不是姿势，是**烘进记录里的坐标系翻转**。拿它去驱动这套
骨架，每个顶点组会绕错轴转，模型立刻散成平面。所以构建时加了一条判据：任一通道
首末帧的 `|w| < 0.02`（即 180°）就把整条片段丢掉。

统计上这条判据很干净：全部 21 条角色片段（步战、步兵、特工、渗透者）都命中，
建筑和载具一条都不命中，只有 `SUANTIVEHICLEVEHICLETECH3_DOOROPEN` 与
`ABBARRACKS_GAG` 两条非角色片段被误伤——丢掉的代价小于画错。

结果：`model pass loaded 36 meshes, 31 animated`（此前 34），角色退回静止姿态
（正确站姿），载具和建筑照常播放。

![tesla trooper](unit-infantry.png)

苏军反载具步兵（磁暴步兵）在设备上的静止姿态：头部、护肩、双臂、双腿都可辨认。
T 字站姿是绑定姿态本身，不是渲染错误。

### 7.6 已知限制

- 状态机还是最简形态：只认「build 播完切 idle」。攻击、开门、升级这些
  需要事件驱动的片段，目前只能作为起始片段被选中，没有触发源。
- 蒙皮在 CPU 上做，每帧按模型复制整份顶点（机场 9,624 个顶点 ≈ 308 KB）。
  场景里 26 个动画建筑同时跑时这笔开销可观，下一版应换成 GPU 骨骼矩阵蒙皮
  （GLES2 的顶点 uniform 上限是 128 个 vec4，机场 28 根骨正好卡在边界上）。
- `bones=0` 的条目（`AlliedWarFactory`、`JapanTechStructure`）是刚性网格，
  没有骨架就没有动画，退回静止姿态。
- 单个条目的片段表是「记录名 → 网格」反查得来的，若两条记录共用同一份网格，
  片段的归属会取第一个命中的，可能出现门动画挂到主体上。
- 角色骨架目前只能摆绑定姿态：片段被 7.5 的判据整条拒收，行走/攻击还看不到。
  真正的解法是把翻转的那一层（很可能与 `p0/p1` 双位置流有关）解出来再做基变换，
  而不是丢片段。
- 同一模型的所有实例共用一个顶点缓冲，因此同一类型的多个单位相位是锁死的；
  它们位置各异，但抬腿的瞬间一致。
