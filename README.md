# Dubbr — Dublagem local de qualquer vídeo para Português (Brasil)

**v2.0.1 (`versionCode 10`)** · **somente arquivo de vídeo** · **100% sem API, sem chave e sem login**

Dubbr pega a **essência do [`autodub.crx`](assets/autodub.crx)** (o arquivo que você enviou ao GitHub) e a transforma de uma extensão presa ao YouTube em um **APK Android e um site** que dublam **qualquer vídeo que você enviar**, inteiramente no aparelho.

## Regras desta versão
- ✅ **Só enviar vídeo**: escolha um arquivo ou compartilhe o vídeo com o app. **Não há campo de link nem integração com YouTube.**
- ✅ **Sem API e sem chave**: nenhum endpoint, token, login ou credencial. ASR, diarização, tradução e vozes rodam **locais** (sherpa-onnx: Whisper + pyannote/WeSpeaker + VoxNexus MT + Supertonic TTS).
- ✅ **Vozes próprias e permanentes por personagem**: cada personagem recebe uma voz fixa (`locked`) que **nunca troca**.
- ✅ **Continuar vídeo**: mantém exatamente as vozes dos personagens anteriores do projeto; só locutores novos ganham voz.
- ✅ **Aba Projetos**: separa todos os vídeos criados, com biblioteca de vozes, histórico e export/import JSON.

## Essência do AutoDub adaptada
| AutoDub (`autodub.crx`) | Dubbr v2.0.0 |
|---|---|
| 1,5x de velocidade | Velocidade padrão **1,5x** no TTS |
| Volume 100% + áudio original abaixado 25% | Volume e ducking configuráveis |
| Legendas bilíngues / só tradução / ocultas | Arquivo **`.srt`** no modo escolhido + overlay no site |
| Transcrição ao lado, tamanho da legenda | Painel de transcrição + ajuste de tamanho |
| Voz Feminina / Masculina | Voz inicial F/M e vozes fixas por personagem |
| Ícones e textos pt-BR | Ícones em `app/src/main/res/drawable/` e `web/icons/` |
| YouTube + `api.autodub.net` | **Qualquer arquivo local + nenhum servidor** |

## Downloads
| Versão | APK |
|---|---|
| **v2.0.1** (versionCode 10) | [`Dubbr-v2.0.1.apk`](https://github.com/Flow77777/Dubbr/releases/tag/v2.0.1) |
| v2.0.0 (versionCode 9) | [`Dubbr-v2.0.0.apk`](https://github.com/Flow77777/Dubbr/releases/tag/v2.0.0) |

Catálogo completo e SHA-256 em [`data/versions.json`](data/versions.json).

## Documentação
- **[Plano completo](docs/PLANO_COMPLETO.md)** — arquitetura, pipeline, projetos, site, roadmap e limitações.
- **[Transformação do autodub.crx](docs/TRANSFORMACAO_AUTODUB.md)** — o que foi analisado e adaptado do arquivo enviado.
- **[Guia de Projetos](docs/PROJETOS.md)** — como usar, continuar vídeos e fazer backup.
- **[Modelos e licenças](docs/MODELS.md)** · [`NOTICE`](NOTICE).
- **Dados versionados:** `data/` (versões, motores, roadmap, schemas) · `assets/autodub.crx`.

## Site (`web/`)
Protótipo estático do site que você quer criar: mesma interface e entradas somente por arquivo, dublagem com as vozes pt-BR do navegador (Web Speech API, sem API/chave), importação do `.srt` gerado pelo APK, projetos em JSON e link para baixar o APK. Pode ser publicado no GitHub Pages.

## Compilar e publicar nova versão
```bash
gh workflow run "Build Dubbr APK" --ref arena/f303d3d8-dubbr
gh run watch
```
O workflow roda testes JVM, compila o AAR nativo (arm64-v8a + armeabi-v7a), gera `Dubbr-v<version>.apk`, calcula SHA-256 e publica o GitHub Release `v<version>`.
