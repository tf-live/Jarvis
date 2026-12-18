# Componentes de terceiros

## openWakeWord (detector de "Hey Jarvis")
- Projeto: https://github.com/dscripka/openWakeWord
- Arquivos: `app/src/main/assets/oww/melspectrogram.tflite`, `embedding_model.tflite`, `hey_jarvis_v0.1.tflite`
- Código do projeto sob licença Apache 2.0. Os modelos pré-treinados são distribuídos sob CC BY-NC-SA 4.0 (uso não comercial).
- O modelo de embedding é derivado do "speech_embedding" do Google (Apache 2.0).

## Fontes
- Orbitron (Matt McInerney) e Rajdhani (Indian Type Foundry), sob SIL Open Font License 1.1, via Google Fonts.

## Bibliotecas
- OkHttp (Square), Apache 2.0.
- TensorFlow Lite (Google), Apache 2.0.
- AndroidX / Jetpack Compose (Google), Apache 2.0.

## Palavras de ativação extras (V3)

- `assets/oww/hey_friday.tflite` ("Hey Friday") e `assets/oww/alfred.tflite` ("Alfred"): modelos da comunidade para openWakeWord, da coleção
  [home-assistant-wakewords-collection](https://github.com/fwartner/home-assistant-wakewords-collection) — licença MIT, © 2023 Florian Wartner.
