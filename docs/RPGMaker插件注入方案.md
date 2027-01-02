# RPG Maker MV/MZ 插件注入方案（对齐 JoiPlay 的实现思路）

> 目的：把「宿主兼容逻辑」从散落的脚本补丁升级成**真正的 RPG Maker 插件**，让 MV/MZ 的
> `$plugins` / `PluginManager` 体系认得它，从而获得插件级的**顺序、参数、开关与可诊断性**。
> 本文件是设计说明，不代表已实现。落地顺序见 §7。

## 1. 结论

JoiPlay 的「插件功能」不是插件加载器，而是三层东西的组合：

| 层 | JoiPlay 的做法 | 本质 |
| --- | --- | --- |
| 响应层 | 拦截 `js/plugins.js`，用 Rhino 求值出 `$plugins`，插入自己的条目再序列化返回 | **改写插件清单** |
| 资源层 | 请求 `js/plugins/JoiMV.js` 时磁盘没有 → 回退 APK assets 里同名文件 | **虚拟插件文件** |
| 脚本层 | JoiMV / JoiMZ / Cheat_Menu / CopyText / PluginOverrides(MZ) 都是普通插件，读写 `PluginManager.parameters()` | **宿主兼容逻辑写成插件** |

Tyranor Next 目前只有「引擎级脚本补丁」（`earlyHtml` 外链 polyfill、`scriptAppends` 追加、
`lateHook` 内联），**完全不参与 `$plugins`**。要做同样的事，不需要引入 Rhino，也不需要
重写 `plugins.js`：解析期在 `$plugins` 数组后面追加一段代码即可，`PluginManager.setup($plugins)`
本来就在 `main.js` 里、晚于 `plugins.js` 执行。

> 官方文档核对见 §8：MV/MZ 官方只规定「怎么写一个插件」，**没有公开加载管线**
> （`$plugins` 条目结构、`PluginManager.setup/loadScript` 时序、出错即抛）。所以本方案与
> JoiPlay 一样，必须以 corescript 源码为事实源。

## 2. JoiPlay 的实现（逆向证据）

### 2.1 插件清单的改写

`cyou.joiplay.joiplay.html.a`（响应工厂）在 `j()` 里按请求文件名分支，命中 `"plugins.js"`
（`smali/a.smali:5603`）时执行：

1. `a.b(File)` 解析原文件（`jadx_java/a.java:197`）：
   - 先 `a.f(text)`（`a.java:256`）：Rhino `evaluateString(pluginsSrc + ";JSON.stringify($plugins)")`
     拿回数组 JSON；
   - 失败则逐行去掉以 `//` 开头的行，再截取第一个 `[` 到 `]` 的文本当 JSON
     （`a.java:203-219`）——这是为了兼容注释与非法字面量。
2. 构造 `ArrayList<MVPlugin>`，按引擎类型追加内置插件（`smali/a.smali:5650-5975`）：
   - `rpgmmv`：`JoiMV`（描述 `Replace StorageManager functions with JoiPlayer functions`），
     可选 `Cheat_Menu`、`CopyText`；
   - `rpgmmz`：`JoiMZ`，可选 `Cheat_Menu`、`CopyText`；
   - 两个引擎都追加 `PluginOverridesMZ`（描述 `Overrides for fixing common plugin bugs`）。
3. 决定插入位置（`smali/a.smali:6023-6071`）：遍历原列表找名为 `FOSSIL` 的条目
   （预加载器，必须第一个跑）——找到就 `addAll(1, ours)`，否则 `addAll(0, ours)`；
   最后 `addAll(overridesMZ)` 追加到末尾。
4. `a.g(list)`（`a.java:269`）把结果重写成 `var $plugins = \r\n` + `JSONObject.toString(4)`，
   再走 `s.a(InputStream)`（Patcher：编码探测 + `patches.json` 文本补丁）后作为响应体。

插入位置的语义值得抄：**宿主插件尽量排在最前**（这样后续游戏插件是在它之上包装，
不会把它覆盖掉），但已知的预加载器必须保持第一。

### 2.2 虚拟插件文件

`PluginManager._path = 'js/plugins/'`，所以清单里的 `name` 会被请求成 `js/plugins/<name>.js`。
这些文件在游戏目录并不存在，靠响应工厂回退到 APK assets：

- `a.j()` 把请求路径归一化成 `html/<相对路径>`（`smali/a.smali:4187-4216`），
  于是 `js/plugins/JoiMV.js` → `assets/html/js/plugins/JoiMV.js`；
- 另外 `PluginOverrides.js` 这种名字直接对应一段 Java 常量字符串
  （`a.java:124` 的 `f4697q`，`smali/a.smali:5179-5256`），连文件都不需要。

### 2.3 决定「装/不装」的三个开关

同 `plugins.js` 分支里读的实例字段：`g`（injectNWJSAPI）、`h`（Cheat Menu）、
`i`（CopyText，仅 MV）。它们来自 `HTMLActivity` 的 Intent extras，即**按启动会话固定**，
运行期不能改（改要重开游戏）。

### 2.4 屏蔽与文本补丁

两道与插件相关的「减法」：

1. **黑名单**（`a.java:118-123`）：`archeia_steamworks.js`、`khascore.js`、`khasgraphics.js`、
   `khasadvancedlighting.js`、`khasultralighting.js`、`clipboard_llule.js`、`consoletrace.js`、
   `savesinlocaldata.js`、`aetherflow_preloadeverything(x).js`、`aries003_weathercontrol.js`、
   `_devtools.js`、`srd_preloadercore.js`、`greenworks.js`。命中直接返回空响应体。
2. **内容特征**（`a.java:118` + `smali/a.smali:4386-4587`）：请求的是 `js/` 下的脚本、且
   正文包含 `Khas.Core = {};` / `Khas.Graphics = {};` / `Khas.Lighting = {};` 时同样置空
   ——防止插件改名绕过文件名黑名单。
3. **Patcher 文本补丁**（`s.java`）：三处来源按优先级叠加
   `/sdcard/JoiPlay/patches.json` → APK `assets/patches.json` → `<游戏目录>/patches.json`，
   按 `rpgmmv`/`rpgmmz`/`tyrano`/`construct`/`html`/`twine` 分组，键支持 `[regex]` 前缀。
   这是按版本劣化插件正文的通用兜底。

> 附带说明：`assets/html/overrides.json` 随包发布，但本版反编译里唯一的消费入口
> `NWJSApi.applyOverrides()` 是 `return str` 的空实现（`jadx_java/n.java:247`），
> 真正的覆写能力在 Patcher 与 `a.java:124` 的内联片段里。

### 2.5 插件自己做的事（说明「插件只是载体」）

`JoiMV.js` 的覆盖点，可以当作「哪些东西适合放在插件里」的清单：

- `Utils.isOptionValid` / `Graphics.isWebGL` 按 `NWJSApi.isWebGL()` 决定 canvas/webgl；
- `StorageManager.isLocalMode` → `true`，`DataManager.loadGlobalInfo` 用 `StorageManager.exists` 过滤空槽；
- `Utils.isMobileDevice`/`isAndroidChrome` → `false`，`Utils.isNwjs` → `true`；
- `Graphics._createRenderer`：PIXI 4 参数（精度、`ROUND_PIXELS`、`SPRITE_BATCH_SIZE`、`NEAREST`、
  `CAN_UPLOAD_SAME_BUFFER=false`）、`textureGC.maxIdle=1`；
- 帧率自适应：`NWJSApi.getFramerate() > 60` 走 `updateMainFluid`，否则 `updateMainFast`；
- 纹理降采样：`_createBaseTexture` 里按 `MAX_TEXTURE_SIZE` 缩图，并修 `Sprite`/`TilingSprite`/
  `Sprite_StateIcon`/`Sprite_Balloon`/`Window_Base.drawIcon` 的帧矩形与缩放；
- `Bitmap.prototype.bltImage`/`rotateHue`/`blur` 等 Bitmap 扩展（供插件与文本补丁使用）。

`JoiMZ.js` 结构相同，只是 MZ 的 API 差异（`ImageManager.iconWidth`、`Graphics._createPixiApp`）。
`PluginOverridesMZ.js` 干脆只有一条：把 `Tilemap.Renderer.prototype._createInternalTextures`
的 `MAX_GL_TEXTURES` 纹理改成 2048×2048 的 `BaseRenderTexture`。

关键点：这些插件都用 `PluginManager.parameters('<名字>')` 读参数，因此**在游戏看来它们和普通插件没有区别**
——`PluginManager._scripts` 里有名字、参数表里有条目、顺序可调。

## 3. Tyranor Next 的现状

### 3.1 已有的注入通道（MV v2 / MZ v2）

`RpgMakerActivity.buildInjectionBundle()`（`engine/.../rpgmaker/RpgMakerActivity.kt:262`）装配四样东西：

| 通道 | 落点 | 现状用途 |
| --- | --- | --- |
| `earlyHtml` | `</head>` 前 | 外链 `/__tyranor__/nwjs_polyfill{,_v1,_v2}.js` + `window.__tyranorRpg={engine,version}` |
| `lateHook` | `</body>` 前内联 | `rpgmaker/__rpg_v12.js`（MV v1/v2）、`__rmmz__.js`（MZ） |
| `scriptAppends` | 指定脚本**末尾追加** | 仅 MZ：`js/rmmz_core.js`、`js/rmmz_managers.js` |
| `internalResources` | `/__tyranor__/**` 内存资源 | 修改器 4 件套、v1 core 覆盖包、polyfill 外链本体 |

本地服务器（`RpgMakerLocalHttpServer`）的能力边界很明确：

- `internalResources` 先于磁盘命中（`serveOne` 373 行），键统一小写、去前导 `/`
  （构造器 71-73 行）——**任意路径都能虚拟化**，包括 `js/plugins/xxx.js`；
- `scriptAppends` 同时覆盖「磁盘文件」与「ASAR 条目」两条分支（401-429 行），
  追加逻辑只做字节拼接、不改编码（`appendedBytes` 548 行）。

### 3.2 缺什么

1. **不参与 `$plugins`**：全仓 assets 里没有一处 `$plugins`（`PluginManager` 只出现在 v1 覆盖的核心里）。
   兼容逻辑散在 `__nwjs_polyfill*.js`、`__rpg_v12.js`、`__hook_rmmz_*.js`，游戏侧无从得知、无法排序、无法关。
2. **没有插件级开关**：只有「会话版本」（v0/v1/v2）与全局/单游戏的几个布尔，粒度到不了单个兼容点。
3. **没有参数通道**：`PluginManager.parameters()` 拿不到任何宿主参数。
4. **没有用户插件目录**，也没有 JoiPlay 那种文本补丁管道。

### 3.3 两处**故意与 JoiPlay 相反**的语义（照抄会出回归）

`rpgmaker/__nwjs_polyfill.js:11-27` 把 `Utils.isNwjs()` 与 `StorageManager.isLocalMode()`
**钉死为 false**（100ms 轮询 + load 再钉一次）。原因：v0/v1 没有真 fs，存档走
`saveDataManager` + 文件化 localStorage；一旦 `isLocalMode` 为真，MV 会走
`StorageManager.saveToLocalFile` → 假 fs → 存档丢失。

所以移植时的硬约束：

- **不要** `StorageManager.isLocalMode = () => true`（JoiMV 的第 3 行就是这句）；
- **不要** `Utils.isMobileDevice = () => false`：MZ 的 `__hook_rmmz_core.js` 靠它为真来取
  `document.documentElement.clientHeight`，改掉会改变画面布局；
- **不要**接管 `Graphics._createRenderer`：`__rpg_v12.js` 在 v2 会话里已经把渲染器交还游戏 core
  （`__rpg_v12.js:44-49`），再包一层会盖掉游戏自己的 `textureGC` 策略。

## 4. 方案：把兼容层升级为「真插件」

### 4.1 总览

```
RpgMakerActivity.buildInjectionBundle()
  ├─ (v2 会话) 读 rpgmaker/plugins/*.js → RpgMakerPluginSpec 列表
  ├─ RpgMakerPluginBoot.build(specs) ──► scriptAppends["js/plugins.js"]
  └─ specs.associate{ assetKey to bytes } ──► internalResources
                                  │
   浏览器请求 js/plugins.js ──────┘ → 原文件 + boot 片段（prepend/append/disable/参数）
   浏览器请求 js/plugins/TyranorCore.js → internalResources 内存响应
                                  │
   main.js: PluginManager.setup($plugins) → 加载我们的插件（顺序/参数与真插件一致）
```

### 4.2 为什么不学 JoiPlay 用 Rhino

| 方案 | 代价 | 风险 |
| --- | --- | --- |
| Rhino 求值 + 重写文件（JoiPlay） | 引入 JS 引擎依赖；每次请求都要解析+序列化 | 会丢掉注释/CRLF/BOM，重排整个文件；解析失败要写降级路径 |
| **解析期追加代码（本方案）** | 不需要解析器，纯字符串生成 | 依赖「`$plugins` 在 `main.js` 之前已构造」这一 MV/MZ 共同事实 |

两种方案结果等价：`PluginManager.setup` 读的是**数组内容**，不是文件文本。
而 `$plugins` 是 `js/plugins.js` 里的 `var $plugins = [...]`，追加代码在其后同步执行，
`unshift`/`push`/改 `status` 全部生效。正文一个字都不用改，编码、BOM、CRLF 原样保留。

### 4.3 Kotlin 侧：清单生成器（纯 Kotlin，可 JVM 单测）

新增 `engine/src/main/java/com/core/rpgmaker/RpgMakerPluginManifest.kt`：

```kotlin
package com.core.rpgmaker

/**
 * 一条注入到 `$plugins` 的插件清单项。
 *
 * [assetKey] 同时是 internalResources 的键与浏览器请求路径：插件脚本按
 * `js/plugins/<name>.js` 提供，与 `PluginManager._path` 的默认值一致，
 * 因此 `PluginManager.setup` 不需要任何改动就能取到它。
 */
internal data class RpgMakerPluginSpec(
    val name: String,
    val description: String,
    val bytes: ByteArray,
    val placement: Placement = Placement.PREPEND,
    val parameters: Map<String, String> = emptyMap(),
) {
    val assetKey: String get() = "js/plugins/$name.js"

    enum class Placement { PREPEND, APPEND }
}

/**
 * 把插件清单编译成追加在游戏 `js/plugins.js` 末尾的一段 JS。
 *
 * 输出以 `\n;` 开头：原文件结尾可能是行注释或漏分号，靠 ASI 兜不住。
 * 生成失败/`$plugins` 不是数组时只打日志，绝不抛错——宿主不能因为注入把自己的游戏弄崩。
 */
internal object RpgMakerPluginBoot {
    fun build(specs: List<RpgMakerPluginSpec>, disabled: List<String> = emptyList()): ByteArray {
        if (specs.isEmpty() && disabled.isEmpty()) return ByteArray(0)
        val text = buildString {
            append("\n;(function(){")
            append("var list=window.\$plugins;")
            append("if(!Array.isArray(list)){console.error('[tyranor] \$plugins not found; plugin injection skipped');return;}")
            append("function put(e,w){for(var i=list.length-1;i>=0;i--){if(list[i]&&list[i].name===e.name){list.splice(i,1);}}")
            append("if(w==='prepend'){list.unshift(e);}else{list.push(e);}}")
            specs.filter { it.placement == RpgMakerPluginSpec.Placement.PREPEND }
                .forEach { append("put(").append(json(it)).append(",'prepend');") }
            specs.filter { it.placement == RpgMakerPluginSpec.Placement.APPEND }
                .forEach { append("put(").append(json(it)).append(",'append');") }
            if (disabled.isNotEmpty()) {
                append("var off={")
                disabled.forEachIndexed { index, name ->
                    if (index > 0) append(',')
                    append(quote(name)).append(":1")
                }
                append("};for(var j=0;j<list.length;j++){var p=list[j];if(p&&off[p.name]){p.status=false;}}")
            }
            append("console.log('[tyranor] plugins='+list.map(function(p){return p.name+(p.status?'':'(off)');}).join(','));")
            append("})();\n")
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private fun json(spec: RpgMakerPluginSpec): String = buildString {
        append("{name:").append(quote(spec.name))
        append(",status:true,description:").append(quote(spec.description))
        append(",parameters:{")
        spec.parameters.entries.forEachIndexed { index, entry ->
            if (index > 0) append(',')
            append(quote(entry.key)).append(':').append(quote(entry.value))
        }
        append("}}")
    }

    /** 最小 JSON 字符串转义（参数值可能含引号/换行/中文）。 */
    private fun quote(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }
}
```

### 4.4 接入 `RpgMakerActivity`

在 `buildInjectionBundle()` 里，`v1Overlay` / polyfill 之后加两处（其余不动）：

```kotlin
// v2 会话才注入：真 fs/env 桥只存在于 v2，v0/v1 保持原样
val tyranorPlugins = if (v2Session) loadTyranorPlugins() else emptyList()
val pluginBoot = RpgMakerPluginBoot.build(tyranorPlugins)

val scriptAppends = buildMap {
    if (webGameType == WebGameType.RPG_MZ) {
        put("js/rmmz_core.js", loadAsset(RPG_MZ_CORE_HOOK_ASSET))
        put("js/rmmz_managers.js", loadAsset(RPG_MZ_MANAGERS_HOOK_ASSET))
    }
    if (pluginBoot.isNotEmpty()) put("js/plugins.js", pluginBoot)
}

val internalResources = modResources + v1Overlay +
    polyfillAssets.associate { it.resourceKey to it.bytes } +
    tyranorPlugins.associate { it.assetKey to it.bytes }
```

```kotlin
/**
 * 读注入插件资产。**清单与资源同源**：只为真的加载到字节的插件生成条目，
 * 因此不会出现「$plugins 里有名字、请求却 404」——那会让
 * `SceneManager.initialize → checkPluginErrors` 直接抛错整局起不来。
 */
private fun loadTyranorPlugins(): List<RpgMakerPluginSpec> {
    val specs = mutableListOf<RpgMakerPluginSpec>()
    fun add(
        name: String,
        asset: String,
        description: String,
        placement: RpgMakerPluginSpec.Placement,
        parameters: Map<String, String> = emptyMap(),
    ) {
        val bytes = loadAssetOrNull(asset)
        if (bytes == null) {
            Log.e(TAG, "plugin asset missing: $asset (plugin $name skipped)")
            return
        }
        specs += RpgMakerPluginSpec(name, description, bytes, placement, parameters)
    }
    add(
        "TyranorCore",
        "rpgmaker/plugins/tyranor_core.js",
        "Tyranor Next host compatibility",
        RpgMakerPluginSpec.Placement.PREPEND,
        mapOf("engine" to if (webGameType == WebGameType.RPG_MZ) "MZ" else "MV"),
    )
    // 后续兼容插件按「先核心、后兼容」的顺序追加在末尾
    return specs
}
```

`RpgMakerLocalHttpServer` **不需要改一行**：`internalResources` 先于磁盘命中，
`scriptAppends` 两条分支都已支持。

### 4.5 生成的 boot 片段长什么样

```js
;(function(){var list=window.$plugins;if(!Array.isArray(list)){console.error('[tyranor] $plugins not found; plugin injection skipped');return;}function put(e,w){for(var i=list.length-1;i>=0;i--){if(list[i]&&list[i].name===e.name){list.splice(i,1);}}if(w==='prepend'){list.unshift(e);}else{list.push(e);}}put({name:"TyranorCore",status:true,description:"Tyranor Next host compatibility",parameters:{"engine":"MV"}},'prepend');console.log('[tyranor] plugins='+list.map(function(p){return p.name+(p.status?'':'(off)');}).join(','));})();
```

### 4.6 JS 侧插件骨架

新增 `engine/src/main/assets/rpgmaker/plugins/tyranor_core.js`（**只做零风险的事**：

注册 API、把加载失败打到 logcat、给其它注入插件一个就绪回调）：

```js
// TyranorCore — Tyranor Next 宿主兼容插件（MV/MZ 通用）
// 由 RpgMakerActivity 虚拟提供为 /js/plugins/TyranorCore.js，
// 并作为 $plugins[0] 进入游戏的插件序列（PluginManager 视角与普通插件一致）。
(function () {
    "use strict";
    if (window.TyranorCore) return;

    var parameters = {};
    try {
        if (window.PluginManager && PluginManager.parameters) {
            parameters = PluginManager.parameters("TyranorCore") || {};
        }
    } catch (e) {}
    var isMZ = false;
    try { isMZ = (Utils.RPGMAKER_NAME === "MZ"); } catch (e) {}
    var session = window.__tyranorRpg || {};
    var listeners = [];

    window.TyranorCore = {
        api: 1,
        engine: isMZ ? "MZ" : "MV",
        version: session.version || "",
        parameters: parameters,
        /** 引擎就绪（数据库已加载）后回调；供后续注入插件替代各自的 setTimeout 轮询。 */
        whenReady: function (fn) {
            if (typeof fn !== "function") return;
            if (window.TyranorCore.ready) { try { fn(window.TyranorCore); } catch (e) { console.error(e); } return; }
            listeners.push(fn);
        }
    };

    // 插件加载失败时先留证据：checkPluginErrors 会在 SceneManager.initialize 里直接 throw
    try {
        if (window.PluginManager && typeof PluginManager.onError === "function") {
            var origOnError = PluginManager.onError;
            PluginManager.onError = function (e) {
                try {
                    console.error("[tyranor] plugin failed to load: " +
                        ((e && e.target && e.target._url) || "?"));
                } catch (e2) {}
                return origOnError.apply(this, arguments);
            };
        }
    } catch (e) {}

    function notifyReady() {
        window.TyranorCore.ready = true;
        for (var i = 0; i < listeners.length; i++) {
            try { listeners[i](window.TyranorCore); } catch (e) { console.error("[tyranor] whenReady failed", e); }
        }
        listeners.length = 0;
    }

    var poll = setInterval(function () {
        var loaded = false;
        try { loaded = !!(window.DataManager && DataManager.isDatabaseLoaded && DataManager.isDatabaseLoaded()); }
        catch (e) {}
        if (!loaded) return;
        clearInterval(poll);
        notifyReady();
    }, 100);
    setTimeout(function () { clearInterval(poll); }, 60000);
})();
```

头注释按官方注解写（MV/MZ 通用 `@plugindesc`/`@author`/`@help`；MZ 另加 `@target MZ`，见 §8.2）：
运行时不解析它，但这样这份文件在编辑器与第三方工具眼里也是一个**合法插件**，日后想单独发布
或让用户手工放进 `js/plugins/` 时不用改写。

**明确不放进 v1 插件的 JoiPlay 覆盖点**（各自需要真机证据与单游戏开关，见 §3.3）：

- `StorageManager.isLocalMode = true`、`Utils.isNwjs = true` → 与 `__nwjs_polyfill.js` 的钉死语义冲突；
- `Utils.isMobileDevice = false` → 改 MZ 画面高度；
- `Graphics._createRenderer` → v2 已交还游戏 core；
- 帧率自适应 `updateMain` → 高刷收益真实但需按机型验证（可作为 `TyranorCore` 参数 `adaptiveFramerate`）；
- 纹理降采样 → 收益明确（`MAX_TEXTURE_SIZE` 超限贴图会空白），但要逐个修 `Sprite` 帧矩形，
  与 §3.1 的 `__hook_rmmz_core.js` 同类改动放一起评审。

### 4.7 执行顺序与必须知道的坑

1. **插件脚本是动态插入的**：MV/MZ 的 `PluginManager.loadScript` 用 `appendChild(script)`
   （`rpgmv-v1/js/rpg_managers.js:2955`），`async=false` 只保证**插件之间**按清单顺序执行，
   并且 `window.onload` 会等它们跑完。但 `lateHook`（`</body>` 前内联）与它们**没有先后保证**。
   ⇒ 插件与 `__rpg_v12.js` 必须各自幂等、互不依赖初始化顺序。
2. **404 会炸整局**：`SceneManager.initialize()` 调 `checkPluginErrors()`（`rpg_managers.js:1917`），
   任一 URL 失败即 `throw new Error('Failed to load: ...')`。清单与 `internalResources`
   由同一份 spec 列表生成，是唯一能靠结构保证的方式——不要手写 `$plugins` 条目。
3. **`$plugins` 形态异常**：个别加密/混淆产物会把 `$plugins` 换成别的写法。boot 判
   `Array.isArray` 失败即打日志返回，游戏照原样跑。
4. **ASAR 大条目**：`serveOne` 对 >256 KiB 的 ASAR 条目走流式分支，**跳过 `scriptAppends`**。
   `plugins.js` 永远不会有这么大，但这条限制要写进注释，别当成通用能力。
5. **`$plugins[0]` 假设**：少数游戏/插件用 `$plugins[0].name` 判断预加载器（JoiPlay 的
   `FOSSIL` 例外就是这么来的）。默认 `PREPEND` 与 JoiPlay 一致，出问题时用 `APPEND`
   或 `disabled` 兜底，不要改全局默认。
6. **命名冲突**：`PluginManager._scripts` 会出现 `TyranorCore`。取宿主专属前缀，别用
   `Tyr*`/`Core` 这类容易被真人插件占用的名字。
7. **`PluginManager.parameters` 会小写化名字**（MV）——参数表键名按小写存，插件里
   用原名取即可，但自己写 `_parameters` 时要留意。

### 4.8 开关与参数的下发链路

新增一个「RPG Maker 插件注入」布尔，按既有链路走（与 `rpgLegacyRenderer` 完全同构）：

| 位置 | 改动 |
| --- | --- |
| `core/settings/EngineSettingsStore.kt` | `KEY_RPG_MAKER_PLUGINS` + getter/setter |
| `core/settings/PerGameSettingsStore.kt` | `F_RPG_MAKER_PLUGINS` |
| `core/game/storage/GameOverridePartitions.kt` | `KEY_RPG_MAKER_PLUGINS` 并加入清理清单 |
| `core/settings/EngineSettingsResolver.kt` | `EffectiveEngineSettings` 新字段 + `resolveBool` 合并 |
| `core/game/launch/EngineLauncher.kt` | `putExtra(LaunchContract.RPG_MAKER_PLUGINS_ENABLED, …)` |
| `engine/.../LaunchContract.kt` | `const val RPG_MAKER_PLUGINS_ENABLED = "rpgMakerPluginsEnabled"` |
| `engine/.../RpgMakerActivity.kt` | 读 extra；`behaviorSignature()` 加入该值（改开关要重建会话） |
| `ui/settings/*` | 设置行（Material/Miuix 按页面既有风格）+ 三语 strings |

参数级开关（如 `adaptiveFramerate`）不要各配一个 Setting：**一个 JSON 参数串**
`rpgMakerPluginOptions` 下发，插件侧读 `PluginManager.parameters`，避免设置页膨胀。

## 5. 二期：用户插件目录（可选）

目标：允许用户把桌面版 `js/plugins/` 里的插件补进手机端（JoiPlay 的 `allowExternalModules` 场景）。

- 目录：`files/rpgmaker/plugins/<gameId>/`（app 私有），或游戏目录下 `tyranor_plugins/`（可写时）；
- 启动时扫描 → 逐个读字节（单插件上限 2 MiB、总数上限 32）→ 并入 `internalResources`
  （键 `js/plugins/<文件名>.js`）+ `APPEND` 条目；
- 参数来自同名 `.json`（RPG Maker 的 `@param` 是注释文本，解析它不划算）；
- 顺序固定为 `TyranorCore`（prepend）→ 用户插件（append，按文件名排序）→ 未来兼容插件；
- 这些脚本与游戏同权（v2 有 `TyranorFs` 桥），必须挂在显式开关 + 单游戏维度之后，
  并在 UI 上写清「第三方代码」提示。

## 6. 三期：文本补丁（JoiPlay `patches.json` 等价物）

现价：`RpgMakerLocalHttpServer` 只能「末尾追加」，做不了「正文替换」。

最小改动（不必引入 Rhino）：

1. 构造参数增加 `scriptReplaces: Map<String, List<Pair<Regex, String>>>`（键同 `scriptAppends`）；
2. 把 `appendedBytes()`（548 行）改成 `transformBytes()`：先按序应用 replace，再拼 append；
3. 两条分支（内存/ASAR 数据、磁盘文件）都改调它，ETag 已经是对**变换后内容**求哈希，语义不变；
4. 补丁文件放 `<game>/tyranor_patches.json` 与 app 私有目录，按 `rpgmmv`/`rpgmmz` 分组，
   便于用户自救；命中时 `Log.i` 打键名，便于排查。

先别做：现价兼容问题应优先通过插件里的运行时判断解决（可关、可诊断），文本补丁是最后手段。

## 7. 落地顺序

1. `RpgMakerPluginManifest.kt` + JVM 单测（顺序/禁用/转义/空清单）；
2. `tyranor_core.js`（仅 API + 错误日志 + whenReady）；
3. `RpgMakerActivity` 接入（v2 会话）+ `Log.i` 打插件清单；
4. Node harness：用真实 `$plugins` 夹具跑生成的 boot，断言 prepend/append/disable/异常形态；
5. 开关链路（§4.8）；
6. 真机样本：一款 MV v2、一款 MZ v2，确认标题画面可达、`[tyranor] plugins=` 日志正确、
   存档读写无变化；再用一个「插件里检查 `PluginManager._scripts`」的样本验证可见性。

## 8. 官方文档核对

结论：**官方有「插件作者规范」，没有「插件加载规范」。** 前者足以让我们的注入产物是一个
「合法插件」，后者只能读 corescript。

### 8.1 MV（有英文官方帮助）

| 文档 | 覆盖内容 | 对本方案的意义 |
| --- | --- | --- |
| [Plugin Specifications](https://rpgmakerofficial.com/product/MV_Help/page/01_11_03.html) | 插件放 `js/plugins/`；**「编辑器会写入 `js/plugins.js`，保存被启用插件的名字与参数」**；`/*:` 注释里的 `@plugindesc`/`@author`/`@param`/`@desc`/`@default`/`@help`；用 `PluginManager.parameters()` 取参数；参数一律是字符串；UTF-8；脚本被立即执行函数包裹；多语言注释码（ja/fr/de/es/it/pt/ru/zh/ko）；`Game_Interpreter.prototype.pluginCommand` 重定义 | 明确 `plugins.js` 是「名字+参数」的清单，由编辑器生成——**宿主替换它的内容属于官方承认的既有形态**；参数是字符串，所以我们的 `parameters` 值也必须是字符串（§4.3 已按此实现） |
| [Enabling Plugins](https://rpgmakerofficial.com/product/MV_Help/page/01_11_09.html) | 插件管理器启用流程、复制文件到 `js/plugins`、Shift 批量改状态、Refresh | 与 `status` 字段语义对应（OFF 只是不加载，条目仍在） |
| [How to Use Aid Tools](https://rpgmakerofficial.com/product/MV_Help/page/01_05.html#p10) | 插件管理器界面：Name / Status / Description / 参数 | 我们的条目带 `description` 更贴近编辑器产物（引擎本身不读它） |
| [プラグイン編](https://rpgmakerofficial.com/product/mv/guide/011_001.html) | 面向使用者：插件是什么、怎么装 | 只讲使用，不涉及加载实现 |

### 8.2 MZ（官方文档为日文「プラグイン講座」+ 编辑器内帮助）

| 文档 | 覆盖内容 | 对本方案的意义 |
| --- | --- | --- |
| [アノテーションに関する解説](https://rpgmakerofficial.com/product/mz/plugin/make/annotation.html) | 完整注解表：`@target`（**固定写 MZ**，用于和 MV 插件区分）、`@plugindesc/@author/@help/@url`、`@param`+`@text/@desc/@default/@type/@parent`、`@type` 全类型（含 `struct<型名>`、`type[]`）、`@command/@arg`、依赖注解 `@base/@orderAfter/@orderBefore`、`@requiredAssets` | ① 我们的插件若要「像真插件」，头注释应带 `@target MZ`；② `@orderAfter/@orderBefore` 说明**官方承认插件顺序是语义的一部分**——注入插件的 prepend/append 策略因此不是实现细节，而是行为契约；③ `@requiredAssets` 解释了为何宿主不应随便改资源搜索路径 |
| [公式プラグインを読み解く](https://rpgmakerofficial.com/product/mz/plugin/make/koushiki.html) | 用 `TextPicture.js` 讲 IIFE、`'use strict'`、`_orig.apply(this, arguments)` 式重定义、`PluginManager.registerCommand` | 与 §4.6 插件骨架的写法一致（IIFE + 幂等 + 保留原实现） |
| [プラグインを作る前準備](https://rpgmakerofficial.com/product/mz/plugin/make/zyunbi.html) | 开发环境、文件放 `js/plugins` | — |
| [ユーザビリティの強化](https://rpgmakerofficial.com/product/mz/new_function/usability.html) | MZ 插件管理器新增警告：**缺 base、非 MZ 插件、顺序错误、指定插件不存在** | 这些校验全在**编辑器**里，运行时不校验；所以运行时注入不会触发任何警告，也不会被编辑器修复——注入条目必须自己保证合法（名字、参数、顺序） |
| [Beginner's Guide to Plugins (1/2)](https://www.rpgmakerweb.com/blog/beginners-guide-to-plugins-part1) · [(2/2)](https://www.rpgmakerweb.com/blog/beginners-guide-to-plugins-part2) | 官方博客：安装插件、参数、插件命令、notetag、更新插件（保留旧条目再 Refresh） | 佐证「`plugins.js` 条目 = 名字+参数+状态」，且**更新插件时旧参数要保留**——与我们「只增改条目、不改游戏原条目」的策略一致 |

### 8.3 官方**没有**文档的部分（必须读源码）

1. `$plugins` 数组条目的确切结构（`name/status/description/parameters`）；
2. `PluginManager.setup` 只在 `status` 为真时 `setParameters` + `loadScript` + 记 `_scripts`；
3. `loadScript` 用 `document.body.appendChild(script)`（`async=false`）→ 动态脚本、`window.onload` 前完成；
4. `SceneManager.initialize()` 里 `checkPluginErrors()` 对加载失败的 URL **直接 throw**；
5. `PluginManager.parameters(name)` 按名字小写索引；
6. MZ 的 `PluginManager.registerCommand` / `Utils.RPGMAKER_NAME` 等运行时 API。

以上六点全部来自 corescript（仓库内 v1 覆盖包 `engine/src/main/assets/rpgmaker/rpgmv-v1/js/rpg_managers.js:2917-2968`
与 `rpg_scenes.js`、`rpg_managers.js:1917`），不是文档结论。JoiPlay 的 Rhino 改写与本文的
「末尾追加」方案，都是在补官方文档缺的这一层。

> 补充：社区有 corescript 的 JSDoc 站（如 [rmmv-api-doc](https://rmmv-api-doc.ruan-cat.com/jsdoc/rpg_managers/PluginManager.html)）
> 与注解速查（[rpg-refuge](https://rpg-refuge.com/threads/a-guide-to-plugin-annotations.314/)），
> 可作为交叉验证，但不是官方来源，评审时仍以仓库里的 corescript 为准。

## 9. 明确不做

- 不引入 Rhino 或任何 JS 引擎；不重写 `plugins.js` 文本；
- 不伪造 NW.js 全局（`__nwjs_polyfill*.js` 已覆盖），不把 `isNwjs`/`isLocalMode` 翻成 true；
- 不注入 JoiPlay 的 `Cheat_Menu`/`CopyText`：项目已有 `__rpgmaker_mod_core.js`/`_ui.js` 修改器，
  且那两个插件依赖 `NWJSApi`/`nw.gui.Clipboard`，语义不同；
- 不做「按插件名全局黑名单」：JoiPlay 的黑名单是它自己生态的历史包袱，
  本项目应优先用可关闭的运行时兼容插件。
