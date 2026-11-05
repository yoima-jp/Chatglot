# Third-party notices

## Bundled sherpa-onnx runtime

Chatglot bundles the Java/JNI runtime from the official
[sherpa-onnx v2.0.1 release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.1),
including the `sherpa-onnx-jvm` classes and native libraries for Windows x64,
macOS x64, macOS arm64, Linux x64, and Linux arm64. sherpa-onnx is licensed under
[Apache-2.0](https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.1/LICENSE).

The sherpa-onnx native bundles include ONNX Runtime, licensed under
[MIT](https://github.com/microsoft/onnxruntime/blob/main/LICENSE).

## Models available for explicit download

Models are not bundled. The installer downloads them only when explicitly called;
each file URL is pinned to a Hugging Face revision and checked against its SHA-256.

- Whisper Tiny, Base, and Small multilingual INT8 artifacts are derived from
  [OpenAI Whisper](https://github.com/openai/whisper), licensed under
  [MIT](https://github.com/openai/whisper/blob/main/LICENSE).
- SenseVoice Small is the FunAudioLLM/FunASR model in sherpa-onnx format. Its
  weights use the [FunASR Model Open Source License Agreement v1.1](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE);
  the sherpa-onnx snapshot's `LICENSE` file points to that agreement. Retain the
  model name and attribution to FunAudioLLM/FunASR when using or redistributing
  the model.
- Omnilingual ASR CTC 300M INT8 uses Meta Omnilingual ASR weights and is licensed
  under [Apache-2.0](https://github.com/facebookresearch/omnilingual-asr/blob/main/LICENSE).

No Sipher source code or model assets were copied. The project was consulted as a
reference only. No Silero VAD model is bundled.
