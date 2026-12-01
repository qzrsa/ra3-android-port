# 原生模型渲染（V8）

V7 把「名称 → 记录 → 隐式偏移 → 载荷」的链路打通了，但画面里还是启发式盒体。
V8 换成了**真实几何 + 真实贴图**：`static.bin` 里的 `W3DMesh` 记录被解析成
顶点/索引缓冲，配套的 DDS 漫反射贴图用自写的 DXT1/DXT5 解码器展开，一次性
送进 GLES2。

格式细节见 `docs/W3D_MESH_FORMAT.md`。

## 1. 新增的原生模块

| 文件 | 职责 |
| --- | --- |
| `native/include/w3dmesh.hpp`、`native/src/w3dmesh.cpp` | `parse_w3d_mesh()`：容器头 → 索引 → 材质 → 顶点区段头 → 顶点声明 → 顶点，全程带越界校验 |
| `native/include/dds.hpp`、`native/src/dds.cpp` | `decode_dds()`：扫描 `DDS ` 魔数（载荷带 12 字节容器前缀）、解析 124 字节头、DXT1/DXT3/DXT5 与未压缩格式统一展开成 RGBA8 |
| `native/android/ra3_jni.cpp` | `nativeMeshLoad(meshPath, ddsPath)` → `Object[]{float[] 顶点, int[] 索引, int[] 贴图尺寸, byte[] RGBA}`；`nativeMeshSummary(path)` → 一行文本摘要 |
| `android/.../gles/ModelRenderer.java` | GLES2 渲染：交错顶点 `px py pz nx ny nz u v`、单次 Lambert + 纹理采样、自动取景、轨道相机 |
| `android/.../gles/ModelViewerActivity.java` | 载入与交互（单指旋转、捏合缩放、双击复位） |

顶点声明是自描述的，所以解析器**不写死步长**：把
`p0:00:3f32 n0:18:3f32 t0:4C:2f32 …` 拆成「名字 → (偏移, 分量数, 类型)」，
再按 `p0 / n0 / t0` 取值。实测三个模型步长各不相同（100 / 92 / 60），
这套逻辑全部适用。

## 2. 两个设备实测

### 盟军机场 `W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN`

```
tri=5817 vert=9624 stride=100 shader=BuildingsSoviet.fx
decl=[p0:00:3f32 p1:0C:3f32 n0:18:3f32 n1:24:3f32 c0:30:4u8n g0:34:3f32
      b0:40:3f32 t0:4C:2f32 t1:54:2f32 i0:5C:4u8 w0:60:4u8n]
bbox=(-48.096,-69.852,-25.614)..(48.096,72.067,41.550)
tex=512x512 DXT1 rgba=1048576
```

画面里能直接认出来：跑道平台、塔台、黄色警示条、地面上的 "3" 号跑道标记，
贴图是 `Texture:ABAirfield`（金属板 + 鹰徽）。截图 `docs/model-airfield.png`。

### 盟军 IFV `W3DMesh:AUIFV_SKN.NEWSKIN`

```
tri=1864 vert=2216 stride=92 shader=ObjectsAllied.fx
tex=256x256 DXT5 rgba=262144
```

步长 92、而且没有 `t1` 流，走的还是同一套声明驱动逻辑。截图
`docs/model-ifv.png`。

### 静态部件 `W3DMesh:AUIFV_SKN.UPGRADE_DEFAULT_MISSILE`

`mesh_count` 字段为 0（静态部件），头部包围盒 `(-8.274,-4.126,-7.667)..(8.238,-0.430,5.323)`
与顶点实测包围盒**逐位相同**——这是「头部 6 个 float 就是几何包围盒」的直接证据。
V8 之前解析器把 `mesh_count == 0` 当错误，导致这类 840 面的部件全部失败，
现在放宽为只拒绝 `> 64`。

## 3. 渲染取舍

- **双面光照**：`float ndl = abs(dot(n, L))`。RA3 的建筑是开放壳体（很多面
  只朝外建一次），关掉背面剔除后若仍用 `max(dot, 0)`，内壁会全黑。
  取绝对值让壳体从任何角度看都读得出体积。
- **法线不发散**：模型已是模型空间，模型矩阵为单位阵，法线直接参与点乘，
  省掉一次 `mat3` 逆转置。
- **UV 垂直翻转**：DDS 行序是自上而下，GL 纹理原点在左下，着色器里
  用 `vec2(u, 1 - v)` 一次性解决，上传时不再翻字节。
- **16 位索引**：GLES2 的 `glDrawElements` 只接受 u8/u16，Java 侧把 `int[]`
  截成 `short[]`；RA3 单个部件的顶点数远低于 65,536（最大的建筑 9,624）。
- **贴图 mipmap**：RA3 贴图是 2 的幂（512×512 / 256×256），可以直接
  `glGenerateMipmap` + `GL_LINEAR_MIPMAP_LINEAR`。

## 4. 已知缺口

1. **模型名 → 贴图名的映射还没打通**。材质里只给了通道名
   （`DiffuseTexture` / `NormalMap` / `SpecMap`），真正的文件名在 `.w3x` 元数据里。
   预览时按前缀手工配对。
2. **蒙皮绑定矩阵不在记录内**。文件长度已被各段精确占满，装不下 24 根骨骼的
   矩阵；这些权重又都是单骨骼刚性绑定，所以静态预览直接用 `p0` 就对，
   但要做动画还得找绑定矩阵（可能在 `static.relo` 或父级元数据里）。
3. **子部件是分开的记录**。载具的车体、炮塔、升级件分别是独立的
   `W3DMesh:<车>.<部件>`，要拼成一辆完整的车需要 `.w3x` 里的挂点信息。
   现阶段一次只显示一个部件。
