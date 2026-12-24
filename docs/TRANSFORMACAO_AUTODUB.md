# Transformação de `autodub.crx` (YouTube) → Dubbr v2.0.0 (qualquer arquivo)

## 1. O que é o arquivo enviado

`assets/autodub.crx` (355 KB) é um **pacote CRX3** (Chrome Extension, formato `Cr24` v3, cabeçalho de 1310 bytes + ZIP) da extensão **AutoDub 1.1.0** (`hi@autodub.net`, Plasmo/React).

Conteúdo extraído (guardado como referência em `assets/autodub/`):
- `manifest.json` — `manifest_version 3`, content script restrito a `https://www.youtube.com/*`, host permissions `api.autodub.net` e R2 Cloudflare.
- `_locales/pt_BR/messages.json` — textos em português do Brasil.
- `content.*.js`, `popup.*.js`, `static/background/index.js` — lógica da extensão.
- `icon16/32/48/64/128.plasmo.*.png` — ícones (copiados para `app/src/main/res/drawable/` e `web/icons/`).

## 2. Como o AutoDub funciona hoje (somente para entendimento)

1. Injeta controles no player do YouTube e captura as **legendas públicas** do vídeo (`youtube/api/timedtext`).
2. Envia o texto para `https://api.autodub.net/api/tts` (`{text, lang, voice, rate, sig, inline}`), autenticado por token de conta (`/api/ext/token`, `/api/me`).
3. Toca o áudio devolvido em tempo real sobre o vídeo, com:
   - `DEFAULT_SPEECH_RATE = 1.5` (“A dublagem costuma demorar mais que o áudio original, por isso 1,5x mantém o ritmo do vídeo”)
   - `DEFAULT_DUB_VOLUME = 100`
   - `DEFAULT_ORIGINAL_AUDIO = "duck"`, `DEFAULT_DUCK_LEVEL = 25`, `MAX_DUCK_LEVEL = 90`
   - `DEFAULT_SUBTITLE_MODE = "bilingual"` (`"translated"` / `"hidden"`), `DEFAULT_SUBTITLE_SIZE = 100`
   - `transcript` opcional ao lado do vídeo, vozes **Feminina / Masculina**, alvo padrão = idioma do navegador.

## 3. O que foi transformado

| Antes (CRX) | Depois (Dubbr v2.0.0) |
|---|---|
| Content script só em `youtube.com` | APK nativo + site: **qualquer arquivo de vídeo** escolhido pelo usuário |
| Legendas do YouTube como fonte | Extração de áudio do arquivo + diarização + Whisper ASR (qualquer idioma) |
| `api.autodub.net` + token/sessão | **Removido**: nenhuma API, nenhuma chave, nenhum login; motores sherpa-onnx locais |
| Voz única por idioma no servidor | **Voz permanente por personagem** (`sid` travado no `project.json`) e continuidade entre vídeos |
| Áudio sobreposto em tempo real no player | Mix offline no arquivo + exportação de **MP4 dublado + `.srt`** + transcrição |
| Configurações do popup | Ajustes do app/site com os mesmos padrões (1,5x, 100%, duck 25%, bilíngue, tamanho 100%, transcrição, F/M) |
| Ícones e textos do CRX | Reaproveitados como ícones do APK/site e base dos rótulos pt-BR |

## 4. Por que não reutilizar o JavaScript do CRX

O código do CRX depende do DOM do YouTube, de `chrome.*` APIs e de `api.autodub.net` com assinatura/sessão — não funciona em Android nem em arquivos locais sem o serviço remoto. Por isso a **essência** (parâmetros, fluxo de controle, legendas, transcrição, vozes, identidade visual) foi portada para Kotlin + Web local, e o **processamento** foi substituído por modelos on-device que não exigem API nem chave.

## 5. Atribuição

`autodub.crx` e seus ícones/textos pertencem ao AutoDub (`autodub.net`); são mantidos neste repositório apenas como referência/ativos fornecidos pelo usuário, conforme `NOTICE`.
