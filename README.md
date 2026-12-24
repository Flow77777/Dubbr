# Dubbr

**Dublagem de vídeos para Português do Brasil com vozes próprias e permanentes por personagem.**

Envie um **arquivo de vídeo** ou cole o **link do vídeo**. O Dubbr detecta o idioma, transcreve, separa os locutores, traduz cada fala para PT-BR e dubla o vídeo criando **uma voz fixa por personagem** — usando a **API do [arena.ai](https://arena.ai)** (configurável em Ajustes) ou geração 100% offline. Ao **continuar um vídeo**, as vozes dos personagens anteriores são preservadas exatamente; apenas locutores inéditos recebem vozes novas. Tudo fica organizado na **aba Projetos**.

## Recursos (v1.0.0)

- **Duas entradas:** enviar vídeo do aparelho (ou compartilhar) **ou** colar link HTTP(S). Links diretos funcionam na hora; para YouTube/TikTok há suporte a um resolvedor yt-dlp opcional.
- **Qualquer idioma suportado → PT-BR:** detecção automática + Whisper ASR + VoxNexus MT (`por_Latn`).
- **Vozes permanentes por personagem:** `voice_id` criado uma única vez no arena.ai (ou `sid` offline), marcado com `locked = true` no projeto. A voz **nunca troca** entre falas nem episódios.
- **Continuar vídeo:** herda os personagens e o `speakerMap` do projeto anterior; só personagens novos ganham voz nova.
- **Aba Projetos:** cards com vídeos, personagens/vozes, abrir/continuar/criar/excluir, exportar/importar JSON e backup opcional no GitHub.
- **APKs versionados no GitHub:**/releases `v1.0.0` com `Dubbr-v1.0.0.apk`, `release-version.json` e SHA-256.

## Downloads

| Versão | APK | Notas |
|---|---|---|
| **v1.0.0** (versionCode 8) | [`Dubbr-v1.0.0.apk`](https://github.com/Flow77777/Dubbr/releases/tag/v1.0.0) | Aba Projetos, link de vídeo, vozes Arena.ai, continuidade · SHA-256 `2fdafeca…fd987` |
| v0.2.5 (versionCode 7) | `v0.2.5` | Pipeline offline estável, streaming mix |

Veja o catálogo completo em [`data/versions.json`](data/versions.json) e o histórico em [`CHANGELOG.md`](CHANGELOG.md).

## Documentação

- **[Plano completo](docs/PLANO_COMPLETO.md)** — arquitetura, pipeline, modelo de dados, estratégia de vozes, releases e roadmap.
- **[Contrato da API de vozes](docs/ARENA_API.md)** — endpoints e configuração do arena.ai.
- **[Guia de Projetos](docs/PROJETOS.md)** — como criar, continuar e fazer backup.
- **[Modelos e licenças](docs/MODELS.md)** — Sherpa-onnx, Whisper, WeSpeaker, Supertonic, VoxNexus.
- **Dados versionados em `data/`:** schemas JSON, catálogo de versões, provedores, roadmap e backups.

## Como configurar as vozes do arena.ai

1. Abra **Ajustes → Vozes dos personagens**.
2. Selecione *Arena.ai* ou *Automático*.
3. Informe o **endpoint HTTPS** (padrão `https://arena.ai/api`), sua **chave de API** e o **modelo TTS**.
4. Toque em *Testar conexão Arena.ai*.
5. Nenhuma credencial é embutida no APK: ficam apenas no aparelho.

Sem chave, o Dubbr usa o modo offline (modelos baixados uma vez no primeiro uso, ~0.7 GB).

## Build e publicação

```bash
gh workflow run "Build Dubbr APK" --ref arena/f303d3d8-dubbr
gh run watch
```
O workflow roda os testes JVM, compila o AAR nativo e o APK, calcula SHA-256 e publica o GitHub Release `v<versionName>` com o APK renomeado.

## Licenças

Código sob a licença em [`LICENSE`](LICENSE); modelos de terceiros conforme [`NOTICE`](NOTICE) e [`docs/MODELS.md`](docs/MODELS.md).
