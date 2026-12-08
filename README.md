# RA3 Android Port（红警3 安卓移植工程）

## 两条路线

本仓库同时有两条互相独立的路线，不要混为一谈：

| 路线 | 做什么 | 是否需要 Winlator/Mobox |
| --- | --- | --- |
| **原生路线（当前主线）** | 按文件格式逆向重写需要的部分：C++17 `.so` + Java GLES 直接读 BIG/RefPack/TGA/W3D，渲染地形与模型，实现建造栏、生产、自动交战、血条、中文标签和多地图 | **不需要**。不启动 `RA3.exe`，就是普通安卓 App |
| **兼容层路线（旁支）** | 用 Box64/Wine（Winlator、Mobox 或 Termux+Box64）直接跑原版 `RA3.exe`；本仓库只提供资源解析工具、兼容层检测和启动脚本生成 | **需要**，APK 不捆绑运行库 |

零售安装是 x86 PE + `.big` 资源包、没有 SAGE 引擎源码，所以**照源码 1:1 重写**不现实；这与上面原生路线按格式逆向重写是两回事。原生路线尚未完整覆盖任务脚本/胜利条件等逻辑，完整原版体验（尤其战役和联网）目前仍依赖兼容层。

## 已实测完成

| 项 | 结果 |
| --- | --- |
| BIG4/BIGF 容器解析 | 本地 33 个归档全部通过偏移/大小合法性校验（`tools/big_tool.py manifest`） |
| 条目提取 | 按资源名从归档流式提取到指定目录，路径穿越已过滤 |
| 安卓工程 | Java + Android SDK 36 / AGP 8.2.2，无第三方依赖，可构建 debug APK |
| 测试机 | `192.168.11.111:5555`（SCG23，arm64-v8a，Android 14），adb 连接正常；APK 已安装并在机上完成解析/提取/脚本生成，详见 `docs/TEST_REPORT.md` |
| 原生层 | C++17 BIG 读取器 + RefPack 解压 + TGA 解码编译为 ARM64 `.so` 并打包；测试机 JNI 自检与纹理解码均 MATCH，详见 `docs/NATIVE_LAYER.md` |
| 纹理格式 | `10 FB` 是 EA RefPack 压缩头，解压后为标准 TGA；PC C++/Python/手机三方 RGBA CRC32 一致（`94cf7696`），详见 `docs/REFPACK_TGA_FORMAT.md` |
| 纹理覆盖率 | 全量 1008 个 `.tga` 条目 100% 可解码（压缩 + 未压缩），见 `analysis/tga_coverage.json` |
| GLES 渲染 | 原生解码的 RGBA 纹理已在测试机用 OpenGL ES 2.0 渲染成功，见 `docs/GLES_RENDER.md` |
| 地图解析 | `.map` 为双层 RefPack + `EAR`/`CkMp` 容器，25 个 chunk 精确解析；修正了早前把资产名表数量误判为 chunk 数的结论，见 `docs/MAP_FORMAT.md` |
| 地形渲染 | 原生解析 235×310 高度图 + 18 张地形纹理，按 `textureIndex*64+subCell` 取 32×32 子块组成 1024×2048 atlas（CRC `2c1b56c3`），PC/手机一致，GLES 2.0 逐格四边形 + Lambert 光照渲染，见 `docs/TERRAIN_RENDER.md` |
| 地图环境 | `GlobalLighting` / `GlobalWaterSettings` / `FogSettings` / `NamedCameras` 已解析并驱动渲染，见 `docs/MAP_ENVIRONMENT.md` |
| 资产流格式 | 大 `.bin` 流使用 `90 FB` + 32 位长度头，`static.bin` 解压 320,187,612 字节校验通过，见 `docs/REFPACK_TGA_FORMAT.md` |
| 对象实体化 | `ObjectsList` 的 1,963 个对象按类型过滤（丢弃 72 个 waypoint、38 个环境音源、约 709 个地面贴花）后，1,127 个绘制为带朝向的立体盒，占地由类型关键字表给出，配色按阵营区分；单击可拾取并显示 `选中: <类型> @ <x>, <y>`，见 `docs/TERRAIN_RENDER.md` |
| 雾与水面 | 片元线性雾取自 `FogSettings`，水面按 `GlobalWaterSettings` 高度条件生成，相机位置由视图矩阵仿射逆求得 |
| 资产流结构 | `manifest` 为 48 字节定长记录 + 17,052 条名称表，名称表基准已解出（`name_base=878616`，对齐得分 3000/3000），`.cdata` 命名 `<类型>.<bundle>.<part>.<data>`，`OnDemandTexture`/`PathMusicTrack` 与分块数一一对应，见 `docs/ASSET_STREAM_FORMAT.md` |
| 隐式偏移 | `.bin` 去掉 4 字节流头后是记录按序拼接，`sum(+0x20)` 与解码长度精确吻合（`320,187,608` vs `320,187,612`；`worldbuilder` 同样差 4），因此资产偏移是累加和 |
| 模型定位 | 类型哈希 `0xC2B1A262` = `W3DMesh`，占 `static.bin` 154.6 MB（48%）；`payload` 命令已能按记录名取出载荷（`ABAIRFIELD_BLD_SKN.NEWSKIN` 1,187,300 字节，CRC `efe69aff`），头部含包围盒与顶点计数 |
| 模型解析 | `W3DMesh` 记录可解析成顶点/索引缓冲：96 字节头 + 三角形平面表 + 索引 + 材质块 + 顶点区段 + 自描述顶点声明 + 骨骼表，1,172,296 字节的载荷能被精确解释干净，见 `docs/W3D_MESH_FORMAT.md` |
| 贴图解码 | 自写 DXT1/DXT2/DXT3/DXT4/DXT5 解码器，与独立参考解码逐像素一致（CRC `9b750383` DXT3、`270aa27e` DXT5）；DXT3 用显式 4 位 alpha，DXT2/DXT4 做预乘还原；`Texture:ABAirfield` 512x512 DXT1 解出盟军机场漫反射（金属板 + 鹰徽 + 警示条） |
| 真实模型渲染 | Android 上用 GLES2 渲染真实建筑与载具：盟军机场 5,817 面 / 9,624 顶点 / 步长 100，盟军 IFV 1,864 面 / 步长 92，均带正确 UV 与 Lambert 光照，见 `docs/MODEL_RENDER.md` |
| 模型包 | `modelpack` 探针把 `ObjectsList` 类型名经阵营前缀换算出资产 stem，从 `static.bin` 取出网格、贴图与骨架打包成 `RA3MPK06`；可选尾参 `TypeOverride:stem` 按 stem 直接加资产（地图没摆的建筑靠它补）。教程包现在 85 条 / 46 MB（地图对象 + 三阵营矿车/矿点 + 14 座苏联建筑 + 12 套施工架 + 10 个帝国卵 + 三阵营其余会缺的建筑）；`tools/anim_pack.py --repair-skeletons` 能给「骨架名就是 stem」的条目补骨架并挂上同名剪辑，`tools/pak_add_asset.py` 能按 `类型:stem` 往已建好的包里追加资产，见下方「施工架骨骼」与「后备资产库」 |
| 地图物体 | `ObjectsList` 的 1,963 个摆位按世界坐标实例化，模型包 36 个类型全部命中（105,979 面）；阵营前缀 `allied` 长度写错曾让整个盟军无模型，候选记录改为「蒙皮优先 + 取最大」，未识别类型不再画占位盒，见 `docs/MODEL_RENDER.md` §8、`docs/map-allied-base.png` |
| 出生点 | `MPPositionList` 是**幌子**：六条记录在全库每张图上都是同一份 11 字节（`01 01 01 ff ff ff ff 00 00 00 00`），没有坐标。真正的出生点是 `ObjectsList` 里 `*Waypoints/Waypoint` 对象——世界 x/y 就是落点，名字藏在属性字典的字符串字段里（`Player_1_Start`）。`parse_waypoints` 只认 `Player_N_Start`，其余航路点（cannes 有 131 个，全是巡逻拐点与镜头位）一律拒绝；两台电脑的第二席没有出生点时退回几何，见 `docs/v95_spawn_west.png`、`docs/v95_minimap_spawns.png` |
| 场景内真实建筑 | 地形场景里按 `modelScale = 格宽/10` 与地形高度实例化真实网格，替换先前的启发式盒体；顶点在 JNI 侧做 Z-up→Y-up 与最低点基线归零，实测 6 栋建筑正确站立在地形上，见 `docs/model-scene.png` |
| 地形高度编码 | u16 高度图是世界高度的 1/32 定点（`6,400 / 200 = 32`，两个锚点来自陆地平台与 `GlobalWaterSettings`）；1 格 = 8 世界单位，港池台坎 1,024 u16 = 4 格，先前的「幕墙」是值域归一化把它放大成 34 格所致，见 `docs/ASSET_STREAM_FORMAT.md` 第 13 节 |
| 水面 | `GlobalWaterSettings` 的 200 换算成 u16 6,400 后落在陆地平台高度，水面平面略低于地面靠深度测试遮挡；原先把世界高度和 u16 直接比较导致水面永远不生成，见 `docs/terrain-water.png` |
| 包加载链 | `.SkuDef` 是级联清单，1.12 递归拉到 1.0 共 13 层 30 个包；后加载的包覆盖前面的（实测 353 个资源被补丁覆盖），`BigSet` 复刻这一语义，MOD 只需在链尾 `add-big`，见 `docs/SKUDEF_LOAD_ORDER.md` |
| 骨骼层级 | `W3DHierarchy` 记录为 12 字节头 + 每骨骼 100 字节（id / 父 / pivot / 四元数 / 4×4），`ABAIRFIELD_BLD_SKL` 28 骨骼单根树；矩阵里的 1.25 是导出残留不是骨骼缩放，进链会把子骨骼 pivot 放大 1.56~1.95 倍，见 `docs/W3D_HIERARCHY.md` |
| 蒙皮装配 | 顶点存骨骼局部空间、`w0` 恒为单骨骼权重 255（纯刚体），装配用 `world[骨骼表[i0]]`；装配后包围盒与 `header_bbox` 逐位相同（`SBBARRACKS`/`SBTECHSTRUCTURE`/`ABAIRFIELD_BLD_SKN`），见 `docs/model-bake-compare.png` |
| 刚性绑定 | 静态流里的网格有两种绑定：`i0 + w0`（平滑蒙皮，每顶点 4 骨 4 权）与**只有 `i0`、权重隐性为 1** 的刚性绑定。旧判据要求 `w0`，把后者当成"没有骨架"、顶点原地不动，于是起重机/战争工厂/反应堆/围墙/三个矿车/盟军与帝国的大部分建筑被拍扁成一叠零件（V89 的"一摞黑方块"就是它）。按刚性绑定装配后 `rest_bbox` 与 `header_bbox` 逐位相等（起重机 z `-8.18..45.51`），建筑还会播 `_BLD` 建造动画并转 `_IDLA`，见 `docs/v89_crane_before.png`、`docs/v89_crane_after.png` |
| 贴图环绕 | 模型贴图的 `WRAP` 改成逐模型判定：UV 越界超过 0.02 的用 `REPEAT`（美术按平铺画的，超级反应堆 v 到 1.955、墙段 u 到 -1.37、起重机 v 到 -0.35），其余仍是 `CLAMP_TO_EDGE`（共享图集，越界像素属于别人）。V89 实测 13 个模型命中，见 `docs/REVERSE_LOG.md` |
| 苏联建筑覆盖 | 14 座可造苏联建筑里，`tutorial.pak` 原先只带 7 座（按地图 `ObjectsList` 打的）。V89 用 `TypeOverride:stem` 补打 8 座（机场/船坞/精炼厂/碉堡/高炮/哨兵枪/铁幕/真空内爆弹）再合并进原包，40→48 条（22→28 MB）。当时留下的**磁爆线圈**曾被判成"全库只有 `_COL` 碰撞网格"——它只是不在零售流的 `static.bin` 里，V92 从 `WBStatic_12.big` 取回网格后已经能造（见下方「后备资产库」）。14 座同框见 `docs/v89_gallery_all.png` |
| 后备资产库 | 零售 `StaticStream.big` 不是资产全集的唯一来源：`WBStatic_12.big`（328 MB，WorldBuilder 用的同一套 `static.manifest` + `static.bin`）里有编辑器必须能摆、而战役从没画过的资产。磁爆线圈就是典型——零售流只带它的贴图 `SBBaseDefenseAdvanced`、碰撞盒 `SBBASEDEFENSEADVANCED_COL` 和骨架，**没有 `W3DMesh`**；WB 流里 `SSBASEDEFENSEADVANCED_SKN.NEWSKIN` 有 886 KB。`modelpack` 的静态库参数现在接受 `主库;后备库`，后备库只贡献主库没有的记录名（不会覆盖零售美术）；运行时按 7 骨骨架装配后 `rest_bbox == header_bbox`（`-14.240,-14.240,0.007` .. `14.240,14.240,63.191`），14 座苏联建筑到此 14/14 可造，见 `docs/v92_coil_k1.png`、`docs/v92_coil_k2.png` |
| 建筑覆盖 | 按 `gamedata.txt` 里 46 个 `constructible` 建筑做覆盖审计：补进 13 座（盟军基地防御/船坞/前哨/超武/超武高级/科技中心，日本基地防御/船坞/精炼厂/超武/超武高级 + 两座超武卵）后，包里 46/46 有网格、45/46 有漫反射图；唯一没图的是 `AlliedOutpost`——两套库里都只有 `AUOUTPOST` 网格、一张 `Outpost` 贴图都没有，是资产本身缺，不是映射写错。全部 512×512 贴图，实测 60 fps / `skin 110 us` / 无 FATAL，见 `docs/v92_row4.png` |
| 施工架骨骼 | 苏联施工架**自带一套骨架**（`W3DHierarchy:SBBARRACKS_SCAFFOLD` 46 骨、`SBWARFACTORY_SCAFFOLD` 118 骨），名字就是脚手架本身、没有 `_skl` 尾巴，所以打包器按 `_skl` 找骨架时一个都找不到。V91 补上「裸 stem 也是骨架名」这条候选后，`skinmesh` 装配出来的 `rest_bbox` 与文件头 `header_bbox` 逐位相等（`-63.301,-44.735,-6.821` .. `50.728,45.121,40.542`），围栏从「散在地上的大号零件」变成立在建筑周围的一圈架体，见 `docs/v91_scaffold_fix.png`。同时修了多部件蒙皮的三个坑：格子条目只蒙第一批部件（`verts=556` → 2924）、各部件骨骼表不同却共用一张 remap（改为逐部件折进 `i0` 后清空）、首批无骨部件让 skin 表整体错位 556 个顶点 |
| 盟军建造节奏 | 盟军的建造序列就是建筑本体上的 `_BLD` 剪辑，但**不是每座建筑都有「从地下升起」**：军营的帧 0 有 685 个顶点在地下，船坞的 45 帧只是吊臂从收起到甩出（包围盒只在 z 上挪 4 个单位、x 侧甩到 -88）。放置时统一 `restartClip` 并用 `stretchClip` 把剪辑拉伸到 `ALLIED_RISE_SECONDS`（2.4 秒），免得剪辑 1.9 秒跑完、剩下的时间建筑干站着等进度条，见 `docs/v92_allied_rise.png` |
| 建造中的动作 | 施工架自己的剪辑（`SBBARRACKS_SCAFFOLD`，500 帧 / 3 通道）只驱动一套**吊钩**：1616 个顶点里 16 个在动，包围盒 z 从 56.33（举起）落到 40.54（放下）再回位；建筑那份 `SBBARRACKS_BLD`（7 通道）打在脚手架骨 1–5 上，实测 752 个墙面顶点**零位移**。帝国的 `JUEGG_UNPACK` 是 0 通道空剪辑，卵的三块网格也全无骨骼。结论：**数据里没有"围栏一根根立起来"的装配动画**，能接的只有吊钩；运行时按 3.4 秒窗口把 500 帧拉伸 6.13 倍播一次（`ModelPass.stretchClip`） |
| 建造显形 | 苏联施工架与帝国卵舱"整体出现 / 整体消失"的问题在 V93 解决：数据里没有装配动画（见「建造中的动作」），于是改在片元着色器里按**网格空间高度**丢弃片元——`ModelPass` 多一个 `uCut` uniform 与 `vLocalY` 插值，`TerrainRenderer` 每帧给出「立起来多少」（0~1，按模型自身高度换算），架体先自下而上立起、建筑在架内自下而上装好、架体再自上而下拆走；卵舱的"展开"也从整体缩放到 0.55→1.0 改成建筑自下而上顶出、舱壳自上而下褪掉。开关 `--ez buildtrace true` 每秒打一行 `age / cut body / cut extra`，实测数值与设计相位一致（age 0.35 → 架体 0.29、主体 0）、60 fps 不变，见 `docs/v93_soviet_rise.png`、`docs/v93_soviet_inside.png`、`docs/v93_japan_unpack.png` |
| 动画播放 | `0x77f97305` 压缩四元数通道解出来的姿态已经进渲染循环：`w3dskin` 缓存「网格+骨架+多片段」，JNI 把每帧姿态直接写进绘制用的 DirectByteBuffer，`ModelPass` 用统一墙钟推进并按片段切换。模型包 v5 每条目带一张片段表，建造动画播一次后自动转 `_IDLA` / `_GAG`，见 `docs/anim-airfield-build.png` |
| 单位 | 带移动片段的条目就是单位：载具 `_IDLA`/`_MOVA`，步兵 `_BIDA`/`_RUNA`。`ModelPass` 每帧比对实例位移来决定播移动还是待机，`TerrainRenderer` 给它一条演示巡逻航线。角色骨架的片段恒带 180° 基翻转，构建时整条拒收，步兵保留正确绑定姿态，见 `docs/unit-patrol.png` |
| 指挥单位 | 点单位选中、选中后点地面下达移动命令：拾取把几何位置经同一 MVP 投影回屏幕（命中圈 44 px），地面点由相机轨道状态解射线求交（不反解 MVP）。文字面板改成浮在视口之上，视口尺寸恒定，触摸与画面 1:1，见 `docs/unit-command.png` |
| 4 位增量流 | 动画块的 `bits` 字段决定增量是 8 位（17 字节/分量）还是 4 位（9 字节/分量，有符号半字节、高半字节在前），步长再乘块头 `VectorLen`。早前把 4 位流按 68 字节读，解出 `w≈0` 的四元数，被误判成「坐标系翻转」整条拒收；按步长解之后角色片段全部回来：`model pass loaded 36 meshes, 34 animated`，步兵能跑（`_BIDA`→`_RUNA`），见 `docs/W3D_ANIMATION.md` §7.5 |
| 模型配色 | 角色贴图是纯灰阶明度图（2.5~4.2）且八成 UV 落在透明黑区，按类型名判定为角色后乘阵营色并用平均色/扩散填透明区；V29 起不再只看饱和度——`JapanPowerPlant`、`JapanNavyScoutShip`、`JapanAntiInfantryVehicle` 同样接近灰阶（5.7~6.5）但贴图自带颜色，强行染色会把电厂和舰船整体染黄/染褐。修正后只有名字以 Infantry/Ranger/Engineer/… 结尾的角色被染色，见 `docs/MODEL_RENDER.md` §9 与 `docs/texture-color-fix.png` |
| 缺贴图补全 | V30 起 `modelpack` 除了 `base` / `base_d` 还尝试编号变体（`…01`、`…_02`）、跨阵营共享图（`GB_Conyard01`）和短后缀回退；列宁格勒图 4 个「有网格无贴图」类型中的 3 个补上：`JULightTransportVehicle_02`、`JUAntiStructureShip01`、`GB_Conyard01`。建造场从灰白块变成有金属细节的贴图，见 `docs/MODEL_RENDER.md` §9.8 与 `docs/missing-texture-fix.png` |
| 贴图别名 | V91 补上两处「美术 stem 与类型名不同名」的别名：建造场网格是 `ABCONYARD_SKN`，共享图是 `GB_Conyard01`，而别名表里只写了类型名拼法 `abconstructionyard`，所以它一直打包成无图；磁爆线圈施工架是 `SSBASEDEFENSEADVANCED_SCAFFOLD`（SS 前缀），图却是 `SBBaseDefenseAdvanced`。`tools/anim_pack.py --repair-textures` 现在能按同一套规则给已有包补图，实测修好 2 条（`docs/v92_conyard.png`）。仍无解的：`SovietAntiVehicleVehicleTech3` 全库没有对应漫反射图 |
| 场景装饰物 | V31 查明树木/雕像/围墙/街道设施不在 `static.bin`，而在 `WBData_12.big` 的 `worldbuilder` 流（15,931 条记录、4,027 个 W3D 网格）。地图 `AssetList` 的 126 个 `GameObject` 哈希与这里的记录一一对应；`tools/build_decor_pack.py` 以流式读取（不整块载入 1.3 GB）补进 81 种装饰物，模型包 18→99 类型，场景从空旷地形变成有树、墙与街景。少数有同名贴图的用真贴图，其余用按类别着色的 1×1 底图避免纯白刺眼，见 `docs/decor-scenery.png` |
| 容器与部件 | V32 把 V31 剩下的 58 个类型逐条对回清单，发现其中 40 种网格名是 `W3DMesh:<名字>.<部件>`（如 `ST_BUILDING01.NEWSKIN_CIV01`、33 个部件的 `YU_ShuttleBus01` 巴士）、8 种人行道只有 `*_SIDEWALKSEGMENT*` 可按城市前缀取用、若干 `_01/_02` 只是换皮肤。包格式升到 `RA3MPK06`（部件数 + 各部件长度），JNI 逐部件解出后合并进同一缓冲、索引按顶点数偏移，`*FILL*`/`*contact_point*`/`*night_glow*` 三类辅助部件丢弃；贴图按「同名 → 同城市同名词 → 同城市道具图集 → 跨城市同名词」四级回填，122/124 命中。模型包 99→144 类型 / 177,229 面 / 59 MB，城墙拱洞改用逐模型 cutout（保留 alpha + `discard`）后真镂空，见 `docs/MODEL_RENDER.md` §10、`docs/decor-street.png` |
| 对象定义 | `static.manifest` 是统一资产清单，92 种类型里 `GameObject` **505 条**就是单位与建筑的完整定义；载荷是「12 字节属性记录（键哈希 / 类型 / 值偏移）+ 值堆」的编译形态，根表定长 127 槽。`tools/object_defs.py` 读出三个字段并与公开数值逐条吻合：血量 `0x39BC62CF`（征召 100、守护者 480、驱逐舰 1200、建造场 4000）、造价 `0x5011B1A4`（兵营 500、机场 1000、建造场 5000）、建造时间 `0xCA4CE4C8`（征召 4s、机场 15s）。`--stats` 导出的表由客户端 `GameData` 读取，选中单位显示 HP/造价/工期并在头顶画血条，见 `docs/unit-hp-bar.png` |
| 建造栏 | 侧栏的按钮就是清单里 `Command_Construct<类型>` 的 125 条，价格/工期来自 V35 的三个字段，阵营/类别/科技级由类型名推出，显示名与武器名由 `--stats` 一起导出。点一项开始计时；**结构**计时到点后进「手持」状态——地图上出现占地框（绿=可建、红=不可建并给出原因），单指拖动移动、点地面放下、顶栏「✕ 取消」退款，见 `docs/v86_place.png`；**单位**从生产它的建筑门口出来（步兵→兵营、载具→战争工厂、空军→机场、海军→船坞）。水上规则同原版：陆地建筑放在水面格子上会被拒绝（`docs/v86_refuse.png`），只有海军船坞能下水，且站在一块按船体方向的矩形浮箱上（甲板 + 裙边 + 四根桩，见 `docs/v86_pontoon.png`）。可继续框选下令（`docs/BUILD_BAR.md`，截图 `docs/build-bar.png`） |
| 伤害数值链 | V38 解出 `WeaponTemplate` 的三层结构（105 槽根表 / 以全零记录分隔的子对象区 / 标量值堆）与弹头字段：`Damage 0x7C33E4E9`、溅射 `Radius 0x1182EA06`、`DamageType 0x46486FF1`；伤害实际在独立的 `<武器>Warhead` 资产里（坦克炮）或武器自身的子对象里（枪械）。弹头的伤害类型与 V36 的护甲表共用同一套 id，于是 `一炮伤害 = Damage × ArmorTemplate[目标][类型]`。守卫者 60 炮 vs 海啸 20 炮、载具护甲 `cannon` 1.00，实测 6.2 秒击毁 vs 理论 6.33 秒，见 `docs/COMBAT.md` |
| 自动交战 | `WeaponData` 读 `weapondata.txt` / `armordata.txt`，`TerrainRenderer` 5 Hz 选最近敌方目标、按冷却开火、扣血带溅射、血量归零沉入地下计击杀；血条照原版重画（黑槽 + 五行色带：黑边、高光、绿、暗绿、黑边，左对齐按血量退，绿→黄→红），
尺寸固定在 46×8 设备像素、按各单位到相机的距离换算，所以远近一样大，见 `docs/v85_bar.png`；每次开火画 0.35 秒曳光带，见 `docs/v83_bars.png`。`--es fight 'a,b'` 一键投下双方开打，`--ez combat false` 关闭，见 `docs/unit-combat.png` |
| 中文化 | `ChineseT.big` 的 `data\gamestrings.csf` 解出 **10,484 条标签**：`" FSC"` 头 + `" LBL"`/`" RTS"` 块，长度字段数的是 16 位字，且**每个字按位取反**（`[` 存成 `0xFFA4`、`请` 存成 `0x7408`），取反后才是正常 UTF-16。对象名就是 `NAME:<类型名全大写>`，505 个对象命中 129（剩下的是废墟/升级件/脚本道具），正好覆盖全部可建造项。`--stats --csf` 多导一列中文名，侧栏与选中行改用它，见 `docs/CSF_STRINGS.md`、`docs/build-bar-chinese.png` |
| 多地图 | V34 拿戛纳（`camp_a02_cannes_smith`）反测 V32 的贴图规则，发现城市映射过拟合：`PROP_NOUNS` 白名单只认列宁格勒的街具，木箱/油桶/沙袋/集装箱/球网等 51 种杂物拿不到图。修正为「图集后缀逐级尝试 + 区域图集 + 兜底任意图集」，并补「唯一后缀匹配」解地图类型丢城市前缀的情况。戛纳 112→159/163 有图，列宁格勒 124/124；实机 190 类型 / 184,893 面 / 18–21 fps，见 `docs/cannes-scene.png` |
| 选中反馈 | 选中环与目标十字贴地绘制：48 段折线、半径由该模型的 bind 顶点算出（坦克的圈明显大于士兵）、抬高 0.0012 世界单位并保持深度测试，透视下自然压成椭圆，见 `docs/unit-marker.png` 与 `docs/W3D_ANIMATION.md` §7.6b |
| 姿态诊断 | 每个条目在烘焙静止姿态后打印实际包围盒（`model pack <i> <type> … box=…`），`minY` 必须为 0、横向尺寸不超过高度 1.3 倍。三阵营反载具步兵量出来都是 20 上下（普通兵 5.6），据此把 V19 记的「角色前倾」判定为误读——那是肩扛发射筒，见 `docs/W3D_ANIMATION.md` §7.5b |
| 资产清单纠错 | `static.bin` 12,039 条记录里还有 `W3DAnimation` 1,572、`W3DContainer` 577、`W3DHierarchy` 559、`GameObject` 505 —— 早前「gameobject 定义不存在」是错的，它们不在 xml 而在记录里 |
| 音效 | 从 0 到 1：XAS ADPCM 按 **76 字节 / 128 样本**（16 头 + 60 数据，4 组共享系数与 20−shift）解码，此前「必须 `mus.exe`」只对 `StaticStream.big` 那两个音乐块成立。名字靠 `WBStringHashes_12.big → stringhashes.xml` 把哈希还原成 `SUHammer_cannonA` 这类「主干_动作_变体」。`tools/sfx_pack.py` 只打 gameplay 会触发的 stem、每类动作留 1–2 变体、24 kHz 两倍抽取，得 **251 个 WAV / 21.7 MB**（含 26 条三阵营 EVA）。路由在 `Sfx.java`：地图里是角色名（`SovietAntiVehicleVehicleTech1`）、音频是单位名（`SUHamme`/`SUHammer`），靠 16 条角色别名 + 最长前缀 + 六字母 trunk 展开对接，实测 16/16 命中、`first stream playing`、60 fps 不变。V133 接入 EVA 播报：建造完成 / 资金不足 / 玩家基地遇袭按阵营选 `Aeva`/`Seva`/`Ieva`，独立 2.5 s 节流且绕过开火预算，实测 `sfx: eva ieva|concomplete playing`，见 `docs/AUDIO_SFX.md` |
| HUD | 全程序化黄铜皮肤（`HudSkin`/`HudPanel`），原版 `Apt.big` 面板图未解出。V130 修协议栏缺框、页签过暗、指令键字形过大；V131 发现 `大厅/目标/区域/脚本` 四个 chip 压住小地图右侧约 40%，改用 `PlateButton` 并移到地图左侧；V132 修开局镜头贴地图边缘露出的浅蓝天空色。验证用 `tools/verify_ui.sh` + `tools/hud_diff.py`，见 `docs/UI_HUD.md` |

## 目录

- `tools/big_tool.py`：Python CLI，`info` / `list` / `extract` / `manifest`。
- `android/app/src/main/java/.../BigArchive.java`：同一格式的 Java 实现，供 APK 使用。
- `android/app/src/main/java/.../MainActivity.java`：资产选择、解析、提取、兼容层检测、启动脚本生成。
- `assets/asset-manifest.json`：本地资源盘点结果（归档、条目数、样例路径）。
- `native/tools/native_probe.cpp`：宿主机探针，`selftest` / `unpack` / `stream` / `terrain` / `atlas` / `env` / `objects` / `types` / `manifest` / `payload` / `mesh` / `tex` / `map` / `hier` / `skinmesh` / `anim` / `animdec` / `animplay` / `modelpack` / `list` / `chunkdump` / `bigpack`。
- `native/build_host_msvc.bat`：没有 zig 的机器上用 MSVC BuildTools 重编宿主机探针（`build_host.sh` 的等价物）。
- `tools/mesh_audit.py` / `tools/mesh_deep_audit.py`：整包审计与逐部件审计。前者报尺寸异常（`wide`/`flat`/`huge`/`no-clip`/`no-tex`），后者报**每个部件有没有 UV 与法线、UV 包围盒越不越界**——尺寸标志全不响的贴图事故靠它定位。
- `tools/dump_pak_tex.py` / `tools/pak_entry_raw.py` / `tools/pak_merge.py`：把包里的贴图导成 PNG（附平均明度、纯黑占比、透明占比）、把条目拆回 `mesh.raw`/`hier.raw`/`*_BLD.raw` 喂给探针、把两份包合并（补建筑不必整包重打）。
- `docs/ASSET_STREAM_FORMAT.md`：`StaticStream` 四件套（`.bin` / `.imp` / `.manifest` / `.relo`）与 `.cdata` 块的字段级说明。
- `tools/build_decor_pack.py`：从 `WBData*.big` 的 `worldbuilder` 流补充地图装饰物网格/贴图，可合并进现有模型包；`tools/build_map_pack.sh` 传入第六个参数（如 `WBData_12.big`）时自动调用。
- `docs/W3D_MESH_FORMAT.md`：`W3DMesh` 记录的字段级布局（分区、顶点声明、材质块、坐标约定）。
- `docs/MODEL_RENDER.md`：设备端真实模型渲染管线与已知缺口。
- `docs/SKUDEF_LOAD_ORDER.md`：`.SkuDef` 包加载链、覆盖顺序与 MOD 接入方式。
- `docs/W3D_HIERARCHY.md`：`W3DHierarchy` 骨骼层级、绑定姿态与顶点空间的最终结论。
- `docs/W3D_ANIMATION.md`：`W3DAnimation` 头部、块表与 `0x77f97305` 压缩通道的解压算术（已解）。
- `native/src/w3danim.cpp`：动画通道解析与反量化（`W3dAnimation` / `decode_channel`）。
- `native/src/w3dhierarchy.cpp`：`animated_world` / `bake_pose`，把动画四元数变成摆好姿势的网格。
- `tools/anim_decode.py`：动画通道参考解码器，打印每根骨骼的转角与单位模长残差，`--emit` 输出 `RA3Q` 轨道。
- `tools/anim_pack.py`：给已有的模型包补上片段，输出 `RA3MPK06`（按整条记录的 CRC 回溯 stem，再按命名规则挂上 `_BLD` / `_IDLA` / `_OPN` / `_GAG` 等全部可用片段；`--repair-skeletons` 同时给缺骨架的条目补上同名骨架，施工架就靠这条才能立起来）。
- `tools/pak_add_asset.py`：往已建好的包里追加/替换条目，资产可以从**任意**一套静态库取（`--static-bin` + `--manifest` 指到 `WBStatic_12` 就行），不必按地图整包重打。参数是 `--asset 类型:stem`，stem 可写 `stem/*`（全部部件）或 `stem/NEWSKIN+NEWSKIN_FENCE`（指定部件）；贴图/骨架/剪辑按 `_skn`→`_d`、`ab`↔`au` 兄弟前缀、`advanced`→基础版、`ss`→`sb` 这几条规则自己找；网格与骨架是**成对挑**的——逐个候选组合交给 `skinmesh` 烘焙，只有 `rest_bbox` 与网格文件头 `header_bbox` 逐位相等的组合才算数（`abnavalyard` 这种名字同时指向两个自洽的模型：裸 stem 是 2989 顶点的船坞本体 + 10 骨，`ABNAVALYARD_BLD` 是 2182 顶点的另一套 + 29 骨，名字分不出来，包围盒能）。磁爆线圈和 13 座建筑就是它补进来的。
- `tools/mesh_audit.py`：整包体检。逐条目烘焙静止姿态，打印顶点/面数/骨骼/骨骼表项数/片段数与包围盒，并标出 `wide`（比高度还宽，多半是武器，也可能是骨架错）、`flat`（像零件不像本体）、`no-clip`（有骨架没动画）、`no-tex`、`no-mesh`。设备日志里的 `model pack … box=` 与它逐位相同，改渲染器之前先跑它。
- `native/src/w3dskin.cpp`：`W3dSkinnedModel` / `build_skinned_model` / `skin_frame`，运行时逐帧蒙皮，一个模型可带多条片段。
- `android/app/src/main/java/com/qzrsa/ra3port/gles/ModelRenderer.java` / `ModelViewerActivity.java`：模型查看器。
- `android/app/src/main/java/com/qzrsa/ra3port/gles/ModelPass.java`：地形场景里的实例化模型通道（自带 program 与 `uMvp`）。
- `native/build_android.sh`：一条命令编译 `libra3native.so` 并放进 `jniLibs`。
- `native/build_host.sh`：一条命令重编宿主机探针 `native_probe.exe`（含全部源文件）。
- `tools/analyze_pe.py` / `tools/extract_type_names.py`：二进制静态 triage 与类型名导出。
- `analysis/`：PE 静态分析 JSON 与引擎类型名清单。
- `docs/BIG4_FORMAT.md`：容器格式说明。
- `docs/OBJECT_DEFS.md`：`GameObject` 载荷布局、已确认的 HP/造价/工期字段、
  `ArmorTemplate` 倍率表与可建造清单。
- `docs/COMBAT.md`：`WeaponTemplate` 三层结构、弹头伤害字段、伤害类型枚举与
  「伤害 × 护甲倍率」的闭环验证。
- `tools/csf.py`：`gamestrings.csf` 读取与解码，`docs/CSF_STRINGS.md` 记录格式与
  对象名映射。
- `docs/REVERSE_LOG.md`：逆向移植的实时本地记录（追加写入）。
- `docs/NATIVE_PORT_PLAN.md`：基于逆向事实的原生移植分期方案。
- `docs/NATIVE_LAYER.md`：C++17 原生层、JNI 打包与设备实测结果。
- `docs/REFPACK_TGA_FORMAT.md`：RA3 纹理的 RefPack + TGA 封装格式与交叉校验。
- `docs/GLES_RENDER.md`：OpenGL ES 2.0 渲染链路、纹理覆盖率与设备实测。
- `tools/scan_textures.py`：全量 `.tga` 可解码性扫描，输出 `analysis/tga_coverage.json`。
- `docs/MAP_FORMAT.md`：`.map` 的双层 RefPack、`CkMp` chunk、高度图与混合贴图字段定义。
- `native/src/map_file.cpp`：原生地图容器 + 地形解析；`native_probe map` / `terrain` 与对应 JNI 方法。
- `docs/TERRAIN_RENDER.md`：地形解析链路、GLES 三维网格、逐格 UV 与相机交互。
- `docs/MAP_ENVIRONMENT.md`：光照 / 水面 / 雾 / 默认相机的字段布局与实测值。
- `native_probe` 新增命令：`env`（地图环境）、`atlas`（导出 atlas）、`stream`（解压资产流）。

## 使用

PC 端盘点与提取（Python 3.9+）：

```bash
python tools/big_tool.py info  "D:/Command and Conquer Red Alert 3/Data/Core12.big"
python tools/big_tool.py list  "D:/Command and Conquer Red Alert 3/Data/Maps12.big"
python tools/big_tool.py extract "D:/Command and Conquer Red Alert 3/Data/Maps12.big" --out extracted
python tools/big_tool.py manifest "D:/Command and Conquer Red Alert 3/Data" --out assets/asset-manifest.json
```

安卓端构建与安装（JDK 17 + Gradle 8.2+ + Android SDK）：

```bash
cd android
gradle assembleDebug
adb connect 192.168.11.111:5555
adb -s 192.168.11.111:5555 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.MatchSetupActivity
```

启动即「战斗设置」（零售版进房那一步）：

- **参战者**：六个座位。1 号是你，其余可加「电脑 N」，每个电脑单独设阵营 /
  难度 / 队伍（点座位上的标签就地切换）。
- **战斗规则**：初始资源（5千 / 1万 / 2万 / 4万）、游戏速度（慢 / 正常 / 快 / 极快）、
  超级武器（开 / 关，关闭后建造表里没有超武建筑，四格协议显示「禁用」）、
  胜利条件（摧毁基地 / 全歼 / 斩首）、颜色（六个色块，玩家自己的部队换色）。
- **队伍**：同队阵营不再互相开火；全同盟时开战按钮会拒绝，并说明原因。
- **战役**：只留一个座位，阵营由关卡决定（`camp_a##` 盟军 / `camp_s##` 苏联 /
  `camp_j##` 帝国），地图列表只显示关卡图，难度是这一模式唯一的旋钮。
- **遭遇战**：自己选阵营，电脑对手开局投一支该阵营的小队，难度影响小队人数与
  敌军伤害。
- 地图来自应用目录里所有含 `.map` 的 `*.big`，模型包按名字配对，`Terrain.big` /
  `gamedata.txt` 存在就一起用；没有硬编码路径。地图以两列牌子排列，选中的那张
  在简报右侧显示**俯视缩略图**（解析器顺带算的带光照预览，压到 320px，磁盘缓存）。
- **胜负**：战场每半秒统计各阵营还剩多少建筑与部队，按房间选的胜利条件判定，
  分出结果后弹出结算卡（胜利 / 失败、用时、歼敌），可「返回大厅」或「留在战场」；
  战场右上角另有常驻的「大厅」按钮。
- **编队**：屏幕底边九块铜牌就是 Ctrl+1..9。点空编号＝把当前选中存进去，点已有
  编号＝召回（相机跟过去），长按＝覆盖；牌上的小数字是活人数，全灭后显示暗红的 0，
  再点会告诉你「已全灭」并清掉这个编队。
- 整个房间（座位、阵营、队伍、难度、规则、胜利条件、颜色、地图）都会记住；
  返回键从战场回到大厅。
- 旧开发者面板仍在：大厅里点「开发工具」，或
  `am start -n com.qzrsa.ra3port/.MainActivity`。
- 遭遇战里的电脑有真正的基地：按玩家同一套顺序买建造基地、发电厂、精炼厂、
  兵营、战车工厂，有收入、会出兵，攒够人就往你的基地推。它按地图的实际范围
  选基地位置，缺电时生产变慢，精炼厂被拆会真的断粮。收入也是真的：一辆矿车
  往返矿点与精炼厂，按归属入账。
- 电脑会看家：院子被人踩进来、或者任何一座建筑掉血，它就把在外的部队叫回来
  （建筑被打比"院子里有人"更早触发，远程拆家也算），打完仗再按原计划出兵。
  它记得是**哪一座**在挨打，部队去那一栋，不是回院子；院子里已经有人数优势时
  它就不叫了，两个探子交给驻防部队。部队满 9 人后每波留 3 个守院子。
- 回防是**按来袭规模派兵**，不是全员回家：威胁按院子环内和挨打建筑周围（0.20）
  的敌人数取大，派 `max(3, 威胁+2)` 个离火点最近的人，6 个以上才全员回。没被叫
  回来的人继续压着地图，下次出征也不会被重复下单。14 秒冷却到了还在打，就再派
  一批最近的（增援），院子里的算"已经在家"。
- 电脑会退：一波打崩之后剩下的人往回走，不再把残兵一个个送进对面的火力里。
  两条判据——血量低于 35% 且**身边**敌人比友军多，这个人自己脱战；这一波存活人数
  掉到自己峰值的 40% 以下，整波撤回基地，并给基地 20 秒重整时间（两个人不叫一波）。
  撤回的人走到院子才算数，中途不会被下一波重新派出去；回到院子里就重新可以出征。
- 电脑会扩张：家里两座精炼厂之后，它会挑一片离每座精炼厂都远、还有矿的矿点，
  在那里盖一座前哨精炼厂，并把新矿车派过去（新车按"这片矿还剩多少 ÷ 已有几辆车"
  分配，不再一律落在家里）。**最多三处**，一处一处开：每开下一处之前，已有前哨
  都得先架满两座炮塔（空着的前哨只会让一辆突袭车停在矿点边上白拿），每处前哨
  多配一辆矿车。丢掉的前哨会把槽位空出来，可以重建。日志里写
  `plans expansion 2 of 3` / `expands: outpost 2 of 3` / `outpost 2 … is gone`。
- 出生点来自地图本身，不是猜的：`Player_N_Start` 航路点（`*Waypoints/Waypoint`
  对象，坐标就是它的世界 x/y）。玩家开在 `Player_1_Start`，第一台电脑开在
  `Player_2_Start`、第二台 `Player_3_Start`；地图没写这一席（比如只有两个出生点的
  图上了两台电脑），或者那一点离玩家基地不到 0.22（战役图里第二席常常是同岛的
  友军位），才退回按几何挑。地图自带基地时仍以"给玩家发基地车 / 直接摆基地"那套
  为准，出生点只是没有基地可依时的落点。缩略图上每个出生点画一个本阵营色的空心圈，
  没人用的席位画成土色——不用侦察也能知道对面从哪边来。矿点也画在同一张图上：
  就是矿车开去的那批 `OreNode` 坐标，一块带深色描边的金色小方片，亮度和尺寸跟着
  剩余储量走，挖空的矿直接从图上消失。缩略图只标"有阵营的东西"（单位和建筑），
  树、石头、栏杆这类道具不画——cannes 有 3553 个实例，其中 3353 个是道具，全画
  就是一整片灰雾，把地形和矿点都盖住了。
- 暂缺：逐座位颜色（本引擎一个阵营就是一支军队，所以颜色属于玩家自己一方）、
  电脑侦察（没有战争迷雾，暂时没有信息价值）。

把一个小归档放进应用私有外部目录后可直接让 App 解析：

```bash
adb -s 192.168.11.111:5555 push English.big /sdcard/Android/data/com.qzrsa.ra3port/files/English.big
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.MainActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/English.big
```

### 交互式地形场景（含单位指挥）

把 `MapsTutorial.big`、`Terrain.big` 与模型包放进应用目录后，可直接开地形场景：

```bash
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname 'data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map' \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es modelpack /sdcard/Android/data/com.qzrsa.ra3port/files/tutorial.pak \
  --es gallery AlliedAntiVehicleVehicleTech3,SovietAntiVehicleVehicleTech3 \
  --ez freeze true
```

- **单指拖动＝框选部队**（拖动超过 14px 即出选框，松手即选；手机会轻震一下），
  **双指拖动＝平移**、捏合＝缩放（以双指中点为锚，指下的地面不会跑偏）、扭转＝旋转；
  右上角地图块左侧的「▭/✥」小方块可以在「单指框选 / 单指平移」之间切换并记住选择，
  下面的「◍」＝视角复位。见 `docs/v87_box.png`、`docs/v87_sel.png`、`docs/v87_mode.png`。
  这套分工来自同类的等轴 RTS《钢铁前线》：框选是手机玩家最需要的动作，不能藏在一个「按住
  不动再拖」的前置手势后面——旧版就是这样，单指拖动去平移，框选永远发现不了。
- 单击单位＝单选（状态栏显示类型名），**没有按住时长的门槛**：慢慢点也算点（旧版 260ms 内不
  抬手就整个吞掉，看着单位按下去却没反应）；选中后逐次单击地面＝按点击顺序追加路径点，
  编队按网格散开；双击单位＝选中同类，双击复位相机并清空选择。
  首次进战场会弹一次手势提示。见 `docs/unit-group-path.png`。
- **开局有基地**。地图自带建造厂（或苏联起重机）就照原样开局；没有的话，模型包里
  有该阵营的基地车就送一辆，底部中央出现「⛏ 展开基地车」——点一下原地展开成建造厂；
  包里连基地车都没有（教程图就是这种）就直接立一座起重机，并说明原因。没有基地时点
  任何建筑，侧栏只回一句「先把基地车展开成建造厂」，既不扣钱也不计时。视距按地图
  格数自适应（约 35 格地面、俯角 41°），开局镜头对的是自己的建造厂而不是地图中心。
- **建不了的建筑当场退款**：模型包里没有某座建筑的网格时，倒计时结束时提示
  「本图没有 X 的模型，已退款」，不会出现"进度跑完了、什么都没来"的假交付。
- 手里拿着建筑时（顶栏显示「军营 · 点地面放下」），单指拖动＝移动占地框、点地面＝放下、
  顶栏「✕ 取消」＝退款；绿框可建、红框附原因（水上/重叠/离自己建筑太远）。见 `docs/v86_place.png`。
- `--es gallery a,b,c` 按类型名把模型摆到地图中央，`--ez freeze true` 冻结自动巡逻，
  `--ez noanim true` 直接画包里的绑定姿态（用来区分「蒙皮错」和「网格错」）；
  `--ef gallerydist N` 覆盖画廊自己算的视距（画廊按 3 列 22 格的网格自取景，一座建筑
  刚好、六座就装不下，拍整排时手动给一个更远的距离）。
- `--es place <类型名>` 跳过建造计时直接进放置态；`--es buy a,b` 走付费生成路径，
  用来验证「单位从哪栋建筑的门出来」。
- `--es base mcv` 在已有基地的地图上额外送一辆基地车（验证展开）；`--ez nobase true`
  开局不给任何基地，用来验证侧栏的「先把基地车展开成建造厂」拦截。
- `--es focus <类型名> --ef dist 0.09` 近景取景某一类对象，`--ei focusindex N` 取第 N 个；
  `--ez water false` 关掉水面、`--ez boxes true` 打开占位盒，用来判断画面异常来自哪里。
- 拍照用三件套：`--ez nobase true`（不立开局基地，画心不被起重机占住）、
  `--ei victory -1`（永不判胜负，否则六秒后"胜利"面板盖住画面）、
  `--es lookat <x,z>` 配合 `--ef camdist`（adb 做不到的双指缩放）；配合
  `--es gallery` 逐个类型近景。注意 `camdist` 只在带 `lookat` 时才被读取，
  单写 `--ef camdist` 是空操作（V99 实测踩到：相机仍是默认 0.16）。
- `--ez noore true` 让缩略图不画矿点：用来分辨"这一帧慢是缩略图画的"还是
  "这一帧慢是三维场景画的"。缩略图自己每换一次贴图数就打一行
  `minimap: N ore fields …` / `minimap: N blips`，屏幕坐标也在里面，截图可以按
  日志坐标逐像素核对。
- `--ez nocull true` 关掉逐实例的视锥剔除（默认开），`--ez culldebug true` 打六平面
  值和第一个被剔除的实例。帧率日志里的 `drawn=67/3554` 就是这轮剔除的结果：cannes
  有 3554 个实例，相机只看到 67 个，20 fps 因此回到 60（见 `docs/REVERSE_LOG.md` V97）。
- `--ez nopropbatch true` 关掉静态道具合批（默认开）：没有主人的树、石头、栏杆在
  建图时按「模型 × 地图格子」烘到世界坐标里，一格里一次 `glDrawElements`。帧率日志
  末尾的 `draws=115+12 merged=3328` 是「合批绘制数 + 逐实例绘制数 / 已合并的道具数」，
  合批本身会在建图时打一行 `prop batches: … props in … draws, … MB`，
  再打一行 `batch cull: … chunks visible holding … props`。关掉它是为了 A/B 截图
  （见 `docs/REVERSE_LOG.md` V99）。
- 每张地图配自己的模型包：`tools/build_map_pack.sh <数据目录> StaticStream.big <地图包> '<地图条目>' <输出.pak>`。
- `--ez nolod true` 关掉远景道具的盒子替身（默认开）：一格道具在屏幕上不足
  10 像素宽时，用模型自己的包围盒画一个八顶点的盒子、颜色取贴图均值，省下来的
  是顶点提交而不是填充。帧率日志的 `far=369/2955` 是「画成盒子的格子数 / 这些格子
  里的道具数」。整图视角（带 `finish`）56.7 ms → 45~50 ms 是盒子替身的功劳，逐像素
  对比见 `docs/REVERSE_LOG.md` V100；V100 当时写的「30 fps → 46 fps」是不带 `finish`
  的管线读数，V103 已纠正。
- `--ez nolightyaw true` 让太阳重新忽略实例的偏航（V101 之前的行为）：法线一直在
  网格空间、光在世界空间，等于每棵树都按「朝北」受光。改完之后两次绘制路径（合批
  与非合批）逐像素只差 0.086%，见 `docs/REVERSE_LOG.md` V101。
- 帧时间取证两件套：`--ez finish true` 在帧末 `glFinish`，测出来的才是真渲染耗时
  （不带它时帧时间既被垂直同步量化，也被管线填满：整图视角不带它是 `16.6 ms / 60 fps`，
  带它是 32 ms）；`--ef res 0.5` 只画四分之一像素，用来分辨「瓶颈在填充还是在提交」。
  两个都只影响测量，不改画面。
- `--ez novbo true` 把静态几何退回客户端数组（默认走显存缓冲对象）：地形 25.4 MB、
  合批道具几十 MB 原来每帧都要被驱动整块拷进显存，现在只上传一次。整图视角（带
  `finish`）45~50 ms → 32~36 ms，默认视角 18.6 ms → 16.7 ms；两条路径逐像素只差
  0.06%，且全在左上角宿主机读数里，见 `docs/REVERSE_LOG.md` V103。
- 全图冒烟测试：`tools/map_sweep.sh [每张等几秒]` 把设备上每个 `.big` 里的地图逐个
  起独立进程跑一遍，打印「地形尺寸 / 实例数 / 矿点数 / 帧率」四列，解析失败直接打
  `PARSE-FAIL`。九张图（六张教程 + cannes + s01 + 对战图）实测全部 60 fps，
  见 `docs/REVERSE_LOG.md` V98。地图条目名必须照抄 BIG 索引里的原字符串——s01 的
  条目带一层同名目录（`camp_s01_leningradcanals_rao/camp_s01_leningradcanals_rao.map`）。
- 分摊帧时间的四把刀：`--ez noterrain`（不画地面）、`--ez noprops`（不画道具与
  单位）、`--ez nologic`（不跑 AI / 战斗 / 建造）、`--ez noalpha`（关掉所有模型的
  alpha 裁剪）。四个都配 `--ez finish` 才读得准，实测结论见 `docs/REVERSE_LOG.md`
  V104：整图机位 33.5 ms 里道具占 21、地形不到 2、逻辑为零，而「关掉 discard 能治
  overdraw」这个假说被 `noalpha` 否掉了（37.6 对 38.6 ms）。
- 地形分块剔除：地面在建网格时按 32×32 quad 切块，每块记顶点区间与包围球，绘制时
  按视锥剔除。`--ez noterraincull true` 退回整块一次画（A/B 用，画面应完全一致）。
  帧率日志里 `chunks=26/100` 是「这一帧画的地形块 / 总块数」，`verts=` 的第二项是
  实际提交的地形顶点：cannes 默认视角 555 384 → 159 744。
- 远处单位的姿态冻结：屏幕上直径不到 60 px 的单位不再每帧重新蒙皮，同一个模型的
  这类实例共用一份冻结姿态（动画第 0 帧）并上传显存。`--ez nofarpose true` 关闭它，
  帧率日志里 `held=190/190` 是「用冻结姿态的实例数 / 其中从显存画的实例数」。
  整图机位 33.5 ms（30 fps）→ 19.5~21.2 ms（47~51 fps），默认近景 `held=0`
  不受影响，见 `docs/REVERSE_LOG.md` V104。
- 地形贴图对账：建图时打一行 `terrain tiles: 1342 of 1472 blocks used, 12 flat
  covering 0.8% of cells`，以及一行 `tex 23/23 from Terrain.big …`。前者数「图集块里
  有多少是纯色的」——纯色块意味着这块贴图没加载、被调色板颜色填了（V105 之前
  `tutorial_advanced` 北缘那片淡紫平台就是四张沥青贴图掉进这条分支）；后者逐个列出
  靠改名匹配到的贴图，例如 `Asphalt05=tmisc_asphalt05.tga(suffix)`。
  实测九张图现在 100% 命中，见 `docs/REVERSE_LOG.md` V105。
- 陡坡换崖面贴图：一格高度台阶在 2 格宽的 quad 上会变成近垂直的面，原来画的是脚下
  那张地面贴图、被沿坡拉长成条纹。现在坡度 `1 - normal.y` 超过 0.62（约 70°）的 quad
  改用这张地图自己的岩石/砾石/崖壁贴图（按 `cliff → rock → stone → gravel → boulder
  → rubble` 找名字，保留原 cell 的 sub-cell）。日志 `cliff texture: Gravel_Yucatan01
  base=192 on 124 quads (0.4%)`。没有这类贴图的地图（如 `tutorial_aicommander`）退回
  按坡度压暗去饱和的着色。`--ez nocliffshade true` 把这两件事一起关掉做 A/B。
- 崖面细分：近垂直的 2 格 quad 再切成 4 个 1 格 quad，台阶宽度和贴图拉伸都减半。
  `--ez nosubdiv true` 只退回旧网格，崖面贴图/着色保持不变；日志
  `cliff mesh: 1765 quads split into 4 (+5295 quads, 5.7% more vertices)`。
  cannes 整图机位（带 `finish`）20.4~22.8 ms，与细分前的 19.4~22.4 ms 同档，
  九图回归全 60 fps，见 `docs/REVERSE_LOG.md` V106。
- 换电脑导入地图：把 PC 上的 `.big` 拷进应用外部目录（和 `Terrain.big`、对应
  `.pak`、`gamedata.txt` 放一起），开始对局界面会自动扫描并在列表里显示。
  地图路径/条目名任意，不需要改代码；已用重新打包的自定义路径
  `data\maps\custom\imported_from_pc.map` 实测打开成功。前提是标准 BIG4/BIGF +
  双层 RefPack 的 RA3 地图，且 `Terrain.big` 里有它引用的地形贴图；模型包不匹配时
  地图照样能开，但单位会退回占位盒。任务脚本/胜利条件等尚未完整移植。
- 多核：蒙皮（每帧约 1462 次）和逐实例矩阵（每个实例一次 `rotateM`，含两次三角函数）
  一起投到工作线程，`--ei skinthreads N` 选 1–8。**默认 1，也就是不并行**——V107 曾
  按 2 定默认，但那个结论测的是一个有缺陷的实现（worker 在 `parkNanos` 里轮询、渲染
  线程自旋空等、没有最小批量判据）。V108 把三处修好后重测，同场景 12 帧统计：
  串行 600 µs，2 线程 1603 µs，3 线程 1249 µs。一帧可并行的活只有约 600 µs，而这颗
  8 核 SoC 是 2.0/2.8/3.36 GHz 大小核，握手和调度成本就吃掉几百微秒到 1 ms，分得越
  细越亏。帧日志现在会把 `serial`/`fanout` 打出来，不然两种运行看不出区别。
  九图回归全 60 fps、崩溃与异常均为 0，见 `docs/REVERSE_LOG.md` V108。
  测量注意：不要用 `--ez finish true` 判余量，那个诊断同步本身会把读数拉到 21~23 ms。
- **地形与贴图（V110，子格与 tile 编码的结论已被 V112 推翻，勿引用本节 (1)(2)(3)）**：  这一版修对了水面判定，但贴图部分的三条推论都是错的。保留只为记录「为什么当时看起来对」：
  (1) 当时认为每个 256px 贴图是 4×4 个 64px 子格 —— **错**，实际是 8×8 个 32px；
  (2) 当时认为 tile 是分层编码 `layer*720 + tex*16 + sub` —— **错**，实际是
      `position + 64*textureIndex`，低 6 位是 8×8 网格的位置码；
  (3) 当时按 (1)(2) 调整了 UV 跨度和 `TILE_PX=64` —— **错**，`TILE_PX` 应为 32。
  唯一仍然成立的是水面部分：cannes 的 `GlobalWaterSettings` 水位 6400 高于全图最高 6349，
  它实际用 `StandingWaterAreas`(FXOceanRA3) + 4 个 `StandingWaveAreas` 表达海面，
  现在检测到局部水域就不画全局平面（s01 与教程图不受影响）。九图仍 60 fps、0 崩溃，
  详见 `docs/REVERSE_LOG.md` V110。
- **地形混合（V113）**：`blends` 数组以前整块跳过，20.6% 的双贴图格被硬切。现在读出尾部
  BlendInfo 表（每记录 18 字节：`i32 secondaryTextureTile + u8[6] blendDirection + u32 + u32`），
  字节数在两图上精确吻合（cannes 18286×18+8=329156、s01 10635×18+8=191438）。`blends[]` 索引
  基准用数据判定为 **1-based**：`rec[b-1]` 时主次不同 76350/越界 0，`rec[b]` 则 4828 个同贴图
  且有越界。顶点格式 12→15 浮点（加 `uvB2 + blend1`），fragment 仅在 `vBlend>0.001` 时二次采样，
  79% 单贴图格不加开销。**权重按方向位置位数近似**（`0.25+0.125*(edges-1)`），缺零售版的
  CornerMask 遮罩表，属不完美替代（V118 已证实该表不存在、按程序化 mask 正解重做）。
  native 与 `tools/blend_records.py` 两套独立实现给出同一数字
  `76383 blend cells, 18286 records`。另记一个易混点：头部 `TextureCellCount` 是 `纹理数×16`
  （记账单位），而 tile 值查找空间是 `纹理数×64`，UV 表必须按后者建。九图 60 fps、0 崩溃。
  详见 `docs/REVERSE_LOG.md` V113。
- **混合正解（V118）**：CornerMask 之谜终结——扫遍 36 个 `.big`（17784 条目）、WorldBuilder
  主程序字符串与 MapCoreLibMod 源码，**零售版没有 CornerMask 遮罩图集**。`transition_*.tga`
  是整幅装饰过渡贴图（如雪地里的一块泥地），alpha 通道基本为空；`BlendDirection` 的 12 个值
  （4 边 + 4 外角 + 4 内角）对应零售 shader 里**程序化**生成的 mask 分支。实现随之重做：
  每格一张 RGBA LUT 纹理（R=6bit 方向、G=8bit 权重、B/A=16bit 次贴图 cell 索引），
  fragment 用世界坐标取格内位置逐像素算带状 mask（边=smoothstep 带、外角=max、内角=min），
  次贴图 UV 由 cell 索引在 shader 里解析重建（mod/floor 算术解码——GLSL ES 1.00 的 fragment
  没有位运算符，Adreno 直接报错），每格连续采样，顺带修掉跨格 quad 上次贴图被拉伸两格的问题。
  顶点格式不变（15 浮点），CPU 侧 `blendShape` 删除。十图基线与 V117 像素差 0.66%
  （全部来自动画单位），60 fps 稳定。详见 `docs/REVERSE_LOG.md` V118。
- **tile 编码（V112，推翻了 V110/V111 的理解）**：tile 值低 6 位**不是子格索引**，是「8×8
  周期里的位置」。公式 `position = (x%8/2)*4 + x%2 + (y%8/2)*16 + (y%2)*2`，
  `tileValue = position + 64*textureIndex`，用 cannes 全部 371475 格验证 **100% 成立**；
  位置码拆位 bit0=rx、bit1=ry、bits2-3=bx、bits4-5=by，**64/64 往返正确**。也就是 256px 贴图
  铺在 8×8 格上、每格 32px（`TILE_PX` 回到 32，V110 改成 64 是错的）。V110 的
  `tile = layer*720 + tex*16 + sub` 能"几乎工作"是因为 720 = 45×16 恰好凑上，贴图索引大体对、
  但取到的裁切与格子位置无关，这正是当时量到「相邻格贴图相同率 0.0%」的根因。修后日志从
  `720 of 720 blocks used` 变成 **`2294 of 2880`**（2880 = 45×64，2294 与 distinct tile 数一致，
  证明映射是双射），悬崖贴图 `base` 从 80 变 320（=5×64）。九图 60 fps、0 崩溃。
  详见 `docs/REVERSE_LOG.md` V112。
- **局部水域（V111）**：V110 关掉全局平面后 cannes 连海也没了，这版按地图自己的多边形补回来。
  `StandingWaterAreas` 结构已完整解出（`u32 count` + 每区 `id / name / depth / 3字节 / bump /
  environment / vertexCount / (x,z)对 / surfaceHeight / type / depthLut`，cannes 的 222 字节
  精确消耗完），16 顶点三角扇形 → 14 个三角形，坐标按 `WORLD_SCALE` 换成格数后走和地形相同的
  `mapX/mapZ`，高度用**每区自己的** `surfaceHeight`（200）而不是全局值。实测镜头移到地图边缘可见
  淡蓝海面与正确海岸线。另核清了「贴图条纹」的疑虑：16 个子格接缝处像素差（17.7/19.1/15.1）
  与纹理内部相邻像素（18.1）同量级，说明是无缝裁切；斜纹是 `Pavement_SaintPetersburg02`
  铺装贴图自身的美术，不是 UV 问题。九图 60 fps、0 崩溃，详见 `docs/REVERSE_LOG.md` V111。
- **联机就绪（确定性模拟）**：多人联网的前提是各端算出的状态完全一致，V109 把这个前提
  补上了。模拟改为固定 **30 Hz tick**（`advanceSimClock`），返回值永远是 1/30 的整数倍，
  不再跟着帧率走；`timeScale` 改为控制每秒走几步而不是步长，免得 2 倍速变成另一套物理。
  单位初始冷却从 `Math.random()` 换成按槽位取值的 splitmix64（整数运算，跨架构逐位相同），
  战斗仲裁与 AI 节拍改成整数计数。新增 `stateHash()` 每秒打一次状态指纹（位置量化到
  1/1024 世界单位，吸收 `Math.sin` 的 1 ulp 跨平台差异），`tools/lockstep_check.sh` 实测
  同种子两次运行 tick 630/660 哈希逐位相同、异种子必然分叉。这仍是**前提而非法功能**：
  指令队列、帧同步、房间与 NAT 穿透、断线重连都还没做，见 `docs/REVERSE_LOG.md` V109。
  开关：`--el seed N`、`--ez nohash true`。

### 建造栏（可造、扣钱、出货）

把 `gamedata.txt`（`python tools/object_defs.py --stats gamedata.txt`）推进应用目录
后，场景底部出现侧栏：阵营页签、资金、可建造项与进度条。

```bash
adb -s 192.168.11.111:5555 push gamedata.txt /sdcard/Android/data/com.qzrsa.ra3port/files/gamedata.txt
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname 'data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map' \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es modelpack /sdcard/Android/data/com.qzrsa.ra3port/files/tutorial.pak \
  --ef dist 0.45 --ez freeze true
```

点一项即开始计时，走完把**真实模型**立到相机焦点旁的地面上并选中，可以接着框选、
点地面下令。按钮、价格、工期、显示名全部来自解出来的资产，不是手写表：
`docs/BUILD_BAR.md`，截图 `docs/build-bar.png` / `docs/build-bar-spawn.png`。

#### 三个阵营的建造方式不一样

放下建筑不是"啪"地出现，而是要演一遍各家自己的建造过程。这套差别不是猜的，
静态流里三家各带一套"建造中"资产：

| 阵营 | 建造中资产 | 过程 |
| --- | --- | --- |
| 盟军 | `AB<名>_BLD_SKN` 网格 + `<网格>_BLD` 动画 | 零件从地面下方升起、拼装到位（45 帧 ≈ 1.9 s） |
| 苏联 | `SB<名>_SCAFFOLD` 网格（围栏 / 管架 / 材料） | 施工架自下而上立起（0–1.2 s）→ 建筑在架内自下而上装好（0.5–2.7 s）→ 架体自上而下拆走（2.7–3.4 s） |
| 帝国 | `JUEGG` 卵舱（`EGGBASE01` + 发光 + 型号件） | 卵舱完整站 1.6 s → 建筑从舱里自下而上顶出，舱壳自上而下褪掉（0.8 s） |

实现上，脚手架与卵不作为独立对象进游戏数组（不进选择、不受伤害、不用清理），
而是挂在实例上的"第二层网格"：`TerrainRenderer` 每个实例记一份
`unitBuildStyle / unitBuildAge / unitBuildExtra`，`ModelPass` 按需绘制，
盟军则只重启建筑自己的 `_BLD`（`restartClip`）——它的动画本身就是整个升起过程。

苏联与帝国的"装配"在数据里**不存在**：V91 翻遍 `W3DHierarchy` / `W3DAnimation`
只找到施工架上那台吊车的 500 帧（钩子下放再抬起），没有任何"逐根立起"的轨道。
所以 V93 改成在着色器里做**自下而上的显形**：`ModelPass` 把实例的网格空间高度
交给片元着色器，高于阈值的片元直接丢弃，`TerrainRenderer` 每帧给出
「立起来多少」（0 = 只有地面上的那一层，1 = 全部）。同一套阈值同时用于
主体和附带的架体/卵壳，只是相位相反——架体先起来、后拆掉，越拆越低。

拍照用的调试开关（`--ef buildslow N` 把整套建造流程拉长 N 倍）：

```bash
--es buildrow "alliedbarracks,sovietbarracks,japanbarracks"   # 三座并排开建
--ef buildslow 6                                              # 放慢 6 倍
--ei frame 12                                                 # 冻在动画第 12 帧
--ez buildtrace true                                          # 每秒打一行 age / 两路显形比例
```

证据图：`docs/v90_allied_rise.png`（盟军四帧）、`docs/v90_soviet_scaffold.png`
（苏联施工架进出）、`docs/v90_japan_egg.png`（卵 → 建筑）、`docs/v90_place.png`
（真实放置流程）；分阶段显形见 `docs/v93_soviet_rise.png`（架体刚起来、建筑只有脚下一截）、
`docs/v93_soviet_inside.png`（建筑在架内升到八成、顶面被切平）、
`docs/v93_soviet_done.png`（架体拆到只剩地面附近）、`docs/v93_japan_pod.png`
（卵舱完整）、`docs/v93_japan_unpack.png`（建筑顶出到 89%）、`docs/v93_soviet_cut_1x.png`
（不打 `buildslow` 的正常节奏，切面最清楚）。

### 伤害与交战（打一炮掉多少血）

把两张表推进应用目录：`--weapondata`（类型 / 武器 / 射程 / 伤害 / 溅射 / 伤害类型 /
弹头来源）与 `--armordata`（按对象类型展开的倍率表）。

```bash
python tools/object_defs.py --weapondata weapondata.txt
python tools/object_defs.py --armordata armordata.txt
adb -s 192.168.11.111:5555 push weapondata.txt armordata.txt \
    /sdcard/Android/data/com.qzrsa.ra3port/files/

adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/s01.big \
  --es mapname 'data/maps/official/camp_s01_leningradcanals_rao/camp_s01_leningradcanals_rao.map' \
  --ef dist 0.40 --ez freeze true \
  --es fight 'alliedantivehiclevehicletech1,japanantivehiclevehicletech1'
```

`--es fight a,b` 投下双方各一个，剩下的自己打：最近的敌方在射程内就开火，扣血
`伤害 × 护甲倍率`，有溅射半径的武器连带周围敌方，血量归零沉入地下并计击杀。
守卫者（60 炮）对海啸（20 炮）实测 6.2 秒击毁，与 380 HP ÷ 60 的理论值吻合。
细节与字段表见 `docs/COMBAT.md`，截图 `docs/unit-combat.png`。
`--ez combat false` 关掉自动交战，`--ei tracerms 3000` 把曳光带寿命拉到 3 秒便于抓图。

## 兼容层路线：跑原版 `RA3.exe` 还需要的条件
1. 安装 Winlator/Mobox 或 Termux + Box64 + Wine（含 D3D9 支持）；APK 只检测并生成脚本，不捆绑这些运行库。
2. 把完整 Windows 游戏目录（约 10 GB）放到手机 `~/ra3`（或兼容层容器内对应路径）。
3. 用兼容层的输入映射配置触摸操作；原版 UI/字体很小，需要外接键鼠或自定义映射。
4. 性能取决于 SOC；大量粒子与战役地图可能掉帧。

## 当前进展（V124）

原生层已能解析 BIG 归档、RefPack 压缩纹理、地图双层容器、高度图/混合贴图与全部对象实例；Android 端用 GLES 渲染真实纹理化的三维地形、崖面、水面与 W3D 模型，并提供建造栏、生产、自动交战、血条、中文标签和多地图扫描。第三方地图自带的 `Additional/Arts/Terrain/*.tga` 也能从地图包自身读取。**V124 修掉了"建筑/单位/载具贴图颜色不对"的根因**：模型包按 stem 打包时把「第一条记录」当成主体，于是凡记录表以 `FX_*` 起头的 stem，整台车都被一颗灯泡代表——苏军侦察车（恐怖机器人）装进去的是 2 KB 的 `fx_lights`、苏军反装甲步兵装的是 `commando` 而不是 `teslatrooper`、日本反结构舰变成自己的 `fx_shield`、所有施工脚手架变成一根旗杆、炼油厂平台变成一张围布。现在改为「优先 `newskin`，否则最大的非噪声记录」，并把履带/翼板/炮管/护盾等模块部件一起合进同一次绘制（天启 6 件、雅典娜 2 件、三阵营基地车 2 件）；`tech3` 这类没有自己贴图的变体回退到 `tech1` 的图；确实没有漫反射图的类型（Outpost、海滩墙、幻影树）从 1×1 纯色改成 64×64 程序化颗粒。模型光照同时从「环境光 + 0.95 平行光」改成按最亮面恰好不溢出的定标，浅色屋顶不再糊成一片白。**V121 起触发区域改为手动开关**：`TriggerAreas` 多边形不再无条件叠加，右上「区域」chip 默认关闭、开启后以小区域淡色块 + 全部区域轮廓线显示（凹多边形、以及跨度超过 80 格的大区域只画轮廓）。V120 当初无条件绘制，cannes 那个 170×186 格的凸三角形在远景机位把半屏地面染成实心洋红，看起来完全像贴图损坏；同图另一机位却正常，正是"随视角切换的大色块"这一特征定位到它。任务目标卡（V119）开局自动弹出。**V122 破解了 `PlayerScriptsList`**：每个玩家的脚本树（组 → 脚本）、每个脚本的条件表与动作表全部可解析，条件名和动作名直接取自地图名字表，因此能直接读出 `Setup - Econ` 在 `CONDITION_TRUE` 下执行 `PLAYER_SET_MONEY` 这类逻辑；cannes 163924 字节、s01 235599 字节、第三方图 37184 字节三图逐字节对账零残留，2712 个动作类型无一落空（格式见 `docs/SCRIPT_FORMAT.md`）。**V123 把它搬进原生层并做成可读面板**：native `parse_scripts()` 与 Python 解析器在三张图上逐行一致（1723 / 2888 / 539 行），右上「脚本」chip 打开四层下钻面板（玩家 → 组 → 脚本 → 条件+动作，带返回栈），只有当前层排版，cannes 2888 行也不卡；没有脚本的地图这个 chip 不出现。详细格式与实测记录见 `docs/ATLAS_OBJECTS.md`、`docs/MAP_FORMAT.md`、`docs/MODEL_RENDER.md`、`docs/REVERSE_LOG.md`；十图画面基线见 `build/baseline/contact.png`。

## 已知限制

- 提取 `.big` 条目时默认给出**原始存储字节**；`.tga` 的 RefPack 压缩已在原生层解码（`native_probe decode` / `bigtex`），其他压缩条目（`.img`、`L280`/`L253` 等）尚未覆盖。
- 没有把 Windows 版 `RA3.exe` 的 D3D9 调用转译到 GLES。原生路线是按文件格式与观测行为重写需要的部分，不是 SAGE 引擎源码移植；任务脚本的**执行**（运行触发器、驱动战局）仍未覆盖，但脚本的**结构**已完全可读：`PlayerScriptsList` 的玩家树、组、脚本、条件名与动作名均可解析（V122 逆向、V123 进 native 并有 viewer 面板，三图逐字节对账，见 `docs/SCRIPT_FORMAT.md`），动作/条件的参数值格式尚未解析。地图的 `MissionObjectives`（任务目标/胜负文本）已可解析并用 `gamestrings.csf` 显示中文（V119，native `csf.cpp`），`TriggerAreas` 触发区域多边形已可解析，并由右上「区域」chip 手动叠加显示（V121，每格 10 世界单位，默认关闭；凹多边形与超大区域只画轮廓）。`WaypointsList` 只含 u32 ID 对，无坐标（带位置的 waypoint 对象在 ObjectsList 里）。
- 仅兼容层路线需要用户自行准备 Box64/Wine 运行库与游戏文件，生成的启动脚本只做存在性检查；原生路线不需要这些。
