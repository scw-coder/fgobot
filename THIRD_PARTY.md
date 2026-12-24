# 第三方组件和数据

| 内容 | 来源和处理 |
| --- | --- |
| 从者名录 | [Mooncell 英灵图鉴](https://fgo.wiki/w/英灵图鉴/数据)，依据 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/deed.zh-hans) 使用。将名称、别名等字段整理为 TSV，补充职阶、星级与显示名映射。名录衍生数据沿用相同许可，仅限非商业使用。 |
| 职阶、星级与礼装 | [Atlas Academy](https://atlasacademy.io/) 的 JP 从者数据和 CN 礼装数据。更新脚本位于 `tools/`。礼装筛选使用由 EquipFaces 生成的 72 × 22 像素特征。 |
| OCR 模型 | [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) 的 PP-OCRv3 中文识别模型，采用 [RapidOCR](https://github.com/RapidAI/RapidOCR) 提供的 ONNX 转换版本。详见 [模型声明](app/src/main/assets/ocr/NOTICE.txt) 和 [Apache 2.0 许可文本](app/src/main/assets/ocr/LICENSE-APACHE-2.0.txt)。 |
| 推理和平台依赖 | 使用 [ONNX Runtime](https://github.com/microsoft/onnxruntime)、[ML Kit](https://developers.google.com/ml-kit)、AndroidX 和 Kotlin。具体版本见 [依赖清单](gradle/libs.versions.toml)。 |
| 游戏界面 | 游戏名称、美术、图标及相关权利归原权利人所有。识别器使用局部界面模板。项目未获游戏官方背书，也不授予第三方素材的使用许可。 |

提交变更时，请勿加入个人账号数据、真实整屏截图或未经确认可分发的素材。
