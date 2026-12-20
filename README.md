# Async Explorer Maps

[中文](#中文简介) | [English](#english)

---

## 中文简介

适用于 **Minecraft 1.21.1 (NeoForge 21.1.267)** 的探险家地图性能优化模组。

### 主要功能
- **零区块加载结构定位**：基于种子与噪声进行结构检测，定位目标结构时无需强制加载区块。
- **异步解析**：异步处理战利品表与制图师村民的探险家地图生成，减少主线程卡顿。
- **快速群系预览渲染**：优化地图上的群系预览渲染速度。
- **可选兼容**：支持与 `Numismatic Overhaul` 的地图交易兼容。

### 构建方式
```powershell
.\gradlew.bat build
.\gradlew.bat test
```

> 本地编译前请将所需的 `numismaticoverhaul-4.0.0.jar` 放入 `libs/` 目录（因许可原因未随仓库分发）。

### 许可证
本项目采用 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) 协议开源，详见 [LICENSE](LICENSE)。

---

## English

A performance optimization mod for **Minecraft 1.21.1 (NeoForge 21.1.267)** that optimizes vanilla and modded Explorer Maps.

### Key Features
- **Zero-Chunk-Loading Structure Detection**: Locates target structures using seed/noise detection without forcing chunk loading.
- **Asynchronous Resolution**: Asynchronously resolves loot and Cartographer villager Explorer Maps to eliminate main-thread stalls.
- **Fast Biome Preview Rendering**: Accelerates biome preview rendering on generated maps.
- **Optional Compatibility**: Compatible with `Numismatic Overhaul` villager map trades.

### Build & Run
```powershell
.\gradlew.bat build
.\gradlew.bat test
```

> Place `numismaticoverhaul-4.0.0.jar` in `libs/` before building locally (third-party JARs are excluded from the repository).

### License
Licensed under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). See [LICENSE](LICENSE) for details.
