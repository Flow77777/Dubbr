# Dubbr v2.0.0 — Plano Completo (sem API, somente arquivo)

**Branch:** `arena/f303d3d8-dubbr` · **APK:** `v2.0.1` (`versionCode 10`) · **Repositório:** `Flow77777/Dubbr`

O Dubbr v2.0.0 reconstrói o aplicativo de dublagem com a **mesma essência do `autodub.crx`** que você enviou ao GitHub, porém transformado de uma extensão presa ao YouTube para um **APK e um site que aceitam qualquer arquivo de vídeo**, **sem usar API alguma, sem chave de API e sem login**.

---

## 1. Requisitos e decisões

| Requisito | Implementação |
|---|---|
| Mesma essência do app anterior | Dublagem PT-BR, vozes próprias e permanentes por personagem, "Continuar vídeo", aba Projetos, APKs versionados no GitHub |
| **Somente enviar vídeo** | Única entrada: botão *Escolher vídeo do aparelho* + compartilhar vídeo (`ACTION_VIEW`). **Sem campo de link, sem YouTube, sem download por URL** |
| **Sem API / sem chave** | Removidos `ArenaVoiceClient`, endpoint, token, chave e sincronização por token. 100% local: Whisper + pyannote/WeSpeaker + VoxNexus MT + Supertonic TTS (sherpa-onnx) |
| **Usar o arquivo enviado ao GitHub** | `assets/autodub.crx` preservado no repositório; ícones extraídos para `app/src/main/res/drawable/` e `web/icons/`; strings pt-BR em `assets/autodub/pt_BR-messages.json`; padrões e fluxo de UX replicados (detalhes em `docs/TRANSFORMACAO_AUTODUB.md`) |
| Traduzir **qualquer vídeo enviado** | Qualquer arquivo de vídeo decodificável pelo Android; detecção automática de idioma de origem → tradução para PT-BR |
| **Site + APK** | APK nativo completo em `app/`; protótipo funcional do site em `web/` (publicável no GitHub Pages), com o mesmo visual e entradas somente por arquivo |

---

## 2. O que foi aproveitado do `autodub.crx`

O arquivo enviado é o **AutoDub 1.1.0** (`autodub.net`), extensão MV3 para Chrome focada em YouTube. A versão original captura legendas do YouTube (`youtube/api/timedtext`) e envia o texto a `api.autodub.net/api/tts` com token de conta. **Nada disso é usado no Dubbr v2.0.0** — mantemos apenas a experiência e os parâmetros que fazem sentido para dublagem local:

| AutoDub (extensão YouTube) | Dubbr v2.0.0 (APK + site) |
|---|---|
| Velocidade padrão **1,5x** (“a dublagem costuma demorar mais que o áudio original”) | `speechRate = 1,5x` no TTS local e no Web Speech API |
| Volume da dublagem **100%** | `dubVolume = 100` |
| Áudio original **abaixado** em **25%** | `duckLevel = 25` configurável (abaixado / manter / silenciar) |
| Legendas **bilíngues** (tradução + original), só tradução ou ocultas | Geração de `.srt` no modo escolhido + overlay no site |
| Tamanho da legenda **100%**, transcrição ao lado | Ajuste no menu Ajustes + painel de transcrição traduzida |
| Voz **Feminina / Masculina** | Voz inicial do 1º personagem (F/M) e vozes fixas por personagem |
| Ícones e textos pt-BR (`_locales/pt_BR/messages.json`) | Ícones do app/site e rótulos em português |
| Preso a `https://www.youtube.com/*` | Qualquer arquivo de vídeo local |
| Servidor `api.autodub.net` + conta | **Nenhum servidor, nenhuma API, nenhuma chave, nenhum login** |

---

## 3. Arquitetura do APK

```
MainActivity (Aba Dublar | Aba Projetos | Aba Ajustes)
 ├─ Entrada única: Escolher vídeo (GetContent / Share ACTION_VIEW)
 ├─ ProjectStore: filesDir/series/<slug>.json + <slug>.bin (vozes)
 ├─ SettingsStore: velocidade, volumes, ducking, legendas, transcrição, voz inicial
 └─ DubbingPipeline (8 estágios, 100% offline)
    1 AudioUtils.extractMono16k (streaming + preflight de RAM)
    2 Diarização (pyannote) + detecção de idioma (Whisper)
    3 ASR por segmento (uma fala por locutor/janela)
    4 Vozes permanentes offline (VoiceCreator + embedding/speakerMap)
    5 Tradução VoxNexus → por_Latn (PT-BR)
    6 TTS Supertonic (speed = 1,5x) + encaixe na janela original
    7 Mix com ducking configurável + volume de dublagem + soft clip
    8 mux em MP4 + legenda .srt + transcrição + VideoRecord no projeto
```

**Módulos novos/changed na v2.0.0**
- `data/SettingsStore.kt` — parâmetros estilo AutoDub; **nenhum campo de API/token**.
- `data/ProjectStore.kt` — projetos/vídeos/personagens, exportação/importação JSON; sem `sourceUrl`.
- `pipeline/DubbingPipeline.kt` — offline-only, retorna `DubbingResult` (MP4 + SRT + transcrição + idioma), `buildSrt()`.
- `pipeline/AudioUtils.kt` — `mixLineInto` com `duckGain` e `dubGain` configuráveis.
- `app/src/main/res/layout/activity_main.xml` — sem modo link, sem aba de API; sliders/spinners AutoDub; player/share/SRT/transcrição.
- `MainActivity.kt` — seleção de arquivo, ajustes, projetos, compartilhamento do resultado.

---

## 4. Vozes permanentes e "Continuar vídeo"

Cada personagem é um `CharacterProfile` com `sid` (índice fixo no `*.bin` de vozes do projeto), `weights` determinísticos, `embedding` de referência e `locked = true`:

1. **Primeiro vídeo**: detecta locutores; para cada locutor novo cria uma voz sintética offline misturando vozes base Supertonic (respeitando *Feminina/Masculina* como voz inicial) e salva no projeto.
2. **Continuar vídeo** (checkbox ou botão *Continuar* na aba Projetos): carrega personagens e `speakerMap` do último vídeo do projeto. Correspondência por **cosseno de embedding ≥ 0,55** ou por `speakerMap` herdado.
3. **Match** → reusa `sid` e `weights` existentes; **a voz nunca é recriada nem trocada**.
4. **Sem match** → cria uma nova voz somente para o locutor inédito. Projetos diferentes têm bibliotecas de vozes independentes.

---

## 5. Aba Projetos

- Lista de cards: nome, nº de vídeos, nº de personagens/vozes.
- Detalhe: *Personagens e vozes permanentes* (`sid` travado) e *Vídeos dublados* (idioma, falas, personagens).
- Ações: **Novo projeto**, **Abrir**, **Continuar** (marca continuação com o projeto selecionado), **Excluir**, **Exportar JSON** e **Importar JSON**.
- Formato em `data/schema/project.schema.json` e `data/schema/voice-profile.schema.json`.

---

## 6. Site (protótipo em `web/`)

`web/index.html` + `web/style.css` + `web/app.js`: site estático sem dependências e sem backend, com a mesma interface e os mesmos padrões do AutoDub:
- Entrada única por arquivo de vídeo (botão ou arrastar), reprodução local no navegador.
- Ajustes: velocidade 1,5x, volume, áudio original abaixado/keep/silêncio, legendas bilíngues/só tradução/ocultas, tamanho, transcrição, voz feminina/masculina.
- Dublagem usando **Web Speech API (`speechSynthesis`, `pt-BR`)** — voz do próprio navegador, **sem API e sem chave** — com ducking do vídeo e overlay de legendas.
- Importa `.srt` gerado pelo APK (para ter transcrição/tradução completa e automática de qualquer idioma) e permite editar a transcrição.
- Aba Projetos com persistência em `localStorage` e export/import JSON.
- Pode ser publicado no **GitHub Pages** e, no futuro, empacotado como WebView APK complementar.

**Limitação honesta do site:** navegadores não oferecem ASR + tradução offline de alta qualidade para qualquer vídeo sem modelos pesados em WASM; por isso o **APK é a versão completa** (Whisper + VoxNexus + Supertonic locais), e o site é a interface web leve/protótipo que consome o `.srt` do APK ou transcrição colada/importada.

---

## 7. Versionamento e publicação no GitHub

- `versionCode = 9`, `versionName = "2.0.0"` em `app/build.gradle.kts`.
- `.github/workflows/build-apk.yml` (`workflow_dispatch`): compila AAR sherpa-onnx apenas para **arm64-v8a + armeabi-v7a** (APK menor e build mais rápido), roda testes JVM, gera `Dubbr-v2.0.0.apk`, calcula SHA-256, grava `release-version.json` e publica a release **`v2.0.0`**.
- `data/versions.json` mantém o catálogo de versões e checksums.

```bash
gh workflow run "Build Dubbr APK" --ref arena/f303d3d8-dubbr
gh run watch
gh release download v2.0.0 -p 'Dubbr-v2.0.0.apk'
```

---

## 8. Dados no GitHub

```
assets/autodub.crx                 # arquivo enviado pelo usuário (preservado)
assets/autodub/manifest.json       # manifesto original
assets/autodub/pt_BR-messages.json # strings pt-BR de referência
app/src/main/res/drawable/         # ícones extraídos do CRX
web/icons/                         # ícones para o site
data/versions.json                 # catálogo de APKs e SHA-256
data/engines.json                  # motores locais + padrões AutoDub
data/roadmap.json                  # roadmap
data/schema/*.json                 # schemas de projeto e voz
docs/PLANO_COMPLETO.md             # este documento
docs/TRANSFORMACAO_AUTODUB.md      # análise do CRX e adaptação
docs/PROJETOS.md                   # guia de uso
docs/MODELS.md                     # modelos e licenças
web/                               # site/protótipo (GitHub Pages)
```

---

## 9. Roadmap (sem API, sempre local)

| Versão | Melhorias |
|---|---|
| **v2.1** | Renomear/apelidar personagens; ouvir prévia de cada voz; selecionar voz feminina/masculina por personagem; exportar SRT embutido no MP4 |
| **v2.2** | Editor de transcrição/tradução antes da síntese; sincronização labial leve; dublagem em lote dentro de um projeto |
| **v2.3** | Modelos ASR/MT/TTS em WASM para o site funcionar 100% offline igual ao APK; publicação em GitHub Pages |
| **v3.0** | APK assinado com keystore de release + AAB para Play Store; acessibilidade e suporte a tablets |

---

## 10. Limitações honestas

- APK de CI é **debug instalável** (não assinado com keystore de release).
- Modelos locais (~0,7 GB) baixados no 1º uso; depois disso 100% offline.
- Vozes offline são **inventadas e consistentes por personagem** (mistura Supertonic), não clonagem fiel do ator original — sem API externa não há clonagem zero-shot de alta fidelidade.
- Vídeos muito longos podem não caber na RAM; o preflight avisa antes de começar.
- O site usa a voz pt-BR do navegador e não faz ASR/MT automáticos sozinho nesta primeira versão; importa `.srt` do APK.
