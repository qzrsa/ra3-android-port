# SkuDef 加载顺序与 MOD 接入

红警3 没有「资源目录」的概念，所有资产都在 `Data/*.big` 里，由根目录下的
`.SkuDef` 文本文件决定**加载哪些包、按什么顺序**。本文记录这套链的格式，
以及它为什么让 MOD 支持变成一件几乎免费的事。

## 1. SkuDef 是级联清单

`RA3_chinese_t_1.12.SkuDef`（零售版中文 1.12）全文只有 5 行：

```
set-exe Data\RA3_1.12.game
add-big Data\scfontpack.big
add-big Data\Maps12.big
add-big Data\Core12.big
add-config RA3_chinese_t_1.11.SkuDef
```

它自己只加 3 个包，用 `add-config` 把 1.11 拉进来；1.11 又拉 1.10……
一路到 1.0，那里才是 14 个基础包。

递归到底得到 **13 层、30 个包**：

```
[0..13]  1.0 的 14 个基础包（MapsCampaign / Terrain / StaticStream / Shaders ...）
[14..16] 1.5 的 Lang-ChineseT11 / Maps5 / Core5
[17..18] 1.6 的 Core6，1.7 的 Core7
[19..20] 1.8 的 Maps8 / Core8
[21..22] 1.9 的 Maps9 / Core9
[23..25] 1.10 的 Maps10 / Core10
[26..27] 1.11 的 Maps11 / Core11
[28..29] 1.12 的 Maps12 / Core12 / scfontpack
```

复现：

```
native_probe sku D:\Command and Conquer Red Alert 3\RA3_chinese_t_1.12.SkuDef
```

## 2. 后加载的包覆盖前面的

这一点不是推测，是零售数据自己证明的。`skuoverlap` 统计同名条目：

```
archives 30  unique 16996  shadowed 353
  data/aptui/fes_m_skirmishgamesetup.version <- [16] [20] [22]
  data/aptui/fem_m_onlinemultiplayer.version <- [16] [20] [22]
  data/aptui/igm_pausemenu.version            <- [20] [26]
```

同一个 `.version` 文件在 Core5、Core8、Core9 里都有，实际生效的是 Core9
（索引最大）。353 个资源是这样被补丁覆盖掉的 —— **官方补丁走的就是
「往链尾 add-big」这一条路，MOD 走的是同一条。**

条目名比较必须**大小写不敏感且斜杠无关**：归档里存的是
`data\static.bin`，而 mod 里可能写成 `Data/Static/Bin` 之类的另一种写法。

```
DATA\STATIC.BIN -> [8] Data\StaticStream.big
Data/Static.Bin -> [8] Data\StaticStream.big
```

## 3. 代码

| 文件 | 职责 |
| --- | --- |
| `native/include/skudef.hpp` / `src/skudef.cpp` | 递归解析 `add-config`，输出 base-first 的层列表与按加载顺序的包列表 |
| `native/include/big_set.hpp` / `src/big_set.cpp` | 按加载顺序叠放的 `BigArchive` 栈，`find()` 从尾部往前扫 |

`BigSet` 没有任何「mod 专用」分支：

```cpp
BigSet set;
set.add_sku_chain("RA3_chinese_t_1.12.SkuDef");
set.add("Mods/Corona/Corona.big");   // 一个 add 就够了

auto data = set.read("data\\static.bin");   // 命中的是 Corona.big 里的那份
```

`Hit` 会带回命中的包下标，排查「这个资源到底从哪个包读的」很方便。

## 4. MOD 什么时候接

日冕（Corona）这类大型 MOD 的做法是提供自己的 SkuDef：

```
set-exe Data\RA3_1.12.game
add-config RA3_chinese_t_1.12.SkuDef
add-big Mods\Corona\Corona.big
```

即 `add-config` 原版 + `add-big` 自己的包。只要有 `BigSet`，这条不需要
任何额外适配。

但**内容层面**的适配要等基础完成后再做，因为 MOD 会引入：

- 新的 `W3DMesh` 变体（不同顶点声明、更多骨骼）
- 新的贴图格式或更大的 DDS
- 新的阵营前缀（日冕有原创阵营），现有 `AB/AU/SB/SU/JB/JU` 换算表需要扩展

在格式解析还在动的时候接 MOD，会把「解析器 bug」和「MOD 数据不一样」
混在一起查。所以顺序是：**现在把加载层做成多包叠加（已完成），
基础稳定后再灌 MOD 内容。**

## 5. 还没做

- Android 侧 JNI 仍是单包入口（`nativeTerrain(bigPath, ...)`），
  还没改成接受 `BigSet`。改动面在于每个 native 入口都要换成
  「路径列表」参数，等有 MOD 需求时一起做更划算。
- `set-search-path big:;.` 的目录直读语义（允许 loose 文件覆盖包内容）
  没有实现。MOD 若走散文件方式而非 big 包，需要这一条。
