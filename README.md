# J.A.R.V.I.S.

Assistente de voz para Android no estilo do JARVIS do Homem de Ferro (TF Eventos).

## O que a V2 faz

- Conversa por voz em tempo real com o **Gemini 3.8 Live**: voz natural, resposta rápida e dá para interromper falando por cima.
- Ativação por voz: diga **"Hey Jarvis"** (detector offline, roda no próprio celular).
- Abre apps, volta para a tela inicial ("fechar" app), controla a música, pede para o Spotify tocar algo, volume, lanterna, timer, alarme, pesquisa e bateria.
- Visual HUD holográfico, legendas ao vivo e registro da conversa.
- Pode ser o assistente padrão do celular (segurar o botão lateral abre o Jarvis já conversando).

## Como instalar

1. Abra a aba **Releases** deste repositório no celular e baixe o `Jarvis.apk` mais novo.
2. Instale por cima da versão anterior.
3. No Jarvis, toque em **Ajustes**, cole a chave da API do Gemini (grátis no Google AI Studio) e libere as permissões.
4. Toque no reator e fale, ou ligue a ativação por voz e diga "Hey Jarvis".

## Como o build funciona

Cada envio para a branch `main` roda o GitHub Actions (`.github/workflows/main.yml`), que compila o app e publica o APK em Releases. Se o build falhar, ele abre uma issue com o erro.

Créditos de terceiros: veja `THIRD_PARTY_NOTICES.md`.
