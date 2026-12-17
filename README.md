# Jarvis

Assistente de voz para Android, inspirado no JARVIS do Homem de Ferro (TF Eventos).

## O que a V1 faz

- Conversa por voz em português (você fala, ele entende, responde falando).
- Cérebro com IA: Gemini (grátis, com limite) ou Claude (pago por uso).
- Abre apps, volta para a tela inicial ("fechar" app).
- Música em qualquer app: tocar, pausar, próxima, anterior; pede para o Spotify tocar algo.
- Volume, lanterna, timer, alarme, pesquisa no Google e bateria.
- Pode ser o assistente padrão do celular (segurar o botão lateral abre o Jarvis já ouvindo).

## Como instalar

1. Abra a aba **Releases** deste repositório no celular e baixe o `Jarvis.apk` mais novo.
2. Instale (o Android pede para permitir instalar apps do navegador).
3. Abra o Jarvis, toque em **Ajustes**, escolha a IA e cole a chave.
4. Toque no círculo e fale.

Cada build novo instala por cima do anterior, sem perder os ajustes.

## Como o build funciona

Cada envio para a branch `main` roda o GitHub Actions (`.github/workflows/main.yml`), que compila o app e publica o APK em Releases. Se o build falhar, ele abre uma issue com o erro.
