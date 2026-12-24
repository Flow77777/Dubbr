# Dubbr — Plano Completo de Produto, Arquitetura e Publicação

**Versão do plano:** 1.0.0 · **APK atual:** `v1.0.0` (`versionCode 8`) · **Repositório:** `Flow77777/Dubbr`

Este documento descreve tudo o que é necessário para criar, manter e evoluir o **Dubbr**: um aplicativo Android (APK) que traduz **qualquer idioma suportado** para **Português do Brasil**, dubla vídeos enviados como **arquivo** ou **link**, cria **vozes próprias e permanentes por personagem** usando a **API de vozes do arena.ai** (com modo offline), mantém essas vozes ao **continuar um vídeo** e organiza tudo em **aba de Projetos**, com **versões de APK numeradas publicadas no GitHub Releases** e **dados estruturados versionados no repositório**.

---

## 1. Objetivos e requisitos

### 1.1 Requisitos do usuário (mapeados 1:1)

| # | Requisito | Como foi resolvido |
|---|---|---|
| R1 | Gerar APK instalável | App Android nativo (Kotlin + Jetpack Material 3), compilado em CI (`build-apk.yml`) |
| R2 | Publicar versões APK no GitHub com números de versão | `versionName`/`versionCode` em `app/build.gradle.kts`, tag `v1.0.0`, asset `Dubbr-v1.0.0.apk`, `release-version.json` com SHA-256, catálogo `data/versions.json` |
| R3 | Traduzir qualquer língua para PT-BR | Detecção automática do idioma + ASR Whisper multilingual + MT VoxNexus (`por_Latn`), com idioma forçável em Ajustes |
| R4 | Duas opções de entrada: enviar vídeo **ou** link | `MaterialButtonToggleGroup` (Arquivo / Link); `ActivityResultContracts.GetContent()` + `VideoFetcher` (HTTP/HTTPS, redirecionamentos,resolvedor yt-dlp opcional) |
| R5 | Dublar usando a API de vozes do arena.ai | `ArenaVoiceClient` com endpoint/chave configuráveis em Ajustes: cria `voice_id` **uma vez por personagem** e sintetiza cada fala com esse ID |
| R6 | Vozes próprias por personagem, **sem trocar** | `CharacterProfile.locked = true`, `provider` + `arenaVoiceId`/`sid` persistidos no `project.json`; matched → reusa, nunca recria |
| R7 | "Continuar vídeo" mantém as vozes **só dos personagens anteriores** | `DubbingOptions.continuation = true`: carrega personagens e `speakerMap` do último vídeo do projeto; embedding + mapa locutor→personagem; apenas locutores **não reconhecidos** ganham voz nova |
| R8 | Aba onde ficam separados todos os vídeos criados como projetos | Aba **Projetos** com lista de cards, detalhe do projeto (vozes + vídeos), criar/renomear/excluir, exportar/importar JSON, "Continuar este projeto" |
| R9 | Dados no GitHub | `data/` com schemas JSON, catálogo de versões, provedores, roadmap e backup opcional enviado via GitHub Contents API pelo app |

### 1.2 Princípios de design

1. **Voz estável é identidade**: a voz de um personagem é um recurso persistente do projeto, nunca um efeito aleatório por fala ou por episódio.
2. **Continuidade explícita**: só há herança de vozes quando o usuário marca *Continuar vídeo* e escolhe o projeto anterior.
3. **Sem segredos embutidos**: endpoint e chave do arena.ai ficam apenas no aparelho (SharedPreferences); o APK não contém credenciais.
4. **Falha honesta**: limites de memória, links inválidos e falhas de API são explicados em português, com fallback configurável.
5. **Versionamento rastreável**: cada APK tem `versionCode`, `versionName`, tag, SHA-256 e notas no GitHub.

---

## 2. Arquitetura

```
┌────────────────────────────────────────────────────────────────────┐
│  MainActivity (3 abas: Dublar | Projetos | Ajustes)                │
│  ├─ Entrada: arquivo (GetContent / Share)  |  link (VideoFetcher)  │
│  ├─ Projeto: criar, escolher, continuar, histórico, backup JSON    │
│  └─ Config: provedor de voz, Arena endpoint/key, idioma, GitHub    │
└───────────────┬──────────────────────────────┬─────────────────────┘
                │                              │
    ┌───────────▼────────────┐    ┌────────────▼─────────────┐
    │  ProjectStore          │    │  SettingsStore           │
    │  filesDir/series/*.json│    │  SharedPreferences       │
    │  + *.bin (vozes off.)  │    └────────────┬─────────────┘
    └───────────▲────────────┘                 │
                │                              │
    ┌───────────┴──────────────────────────────▼─────────────┐
    │  DubbingPipeline (8 estágios, progresso 0..100)        │
    │  1 AudioUtils.extractMono16k (streaming, teto de RAM)  │
    │  2 Diarização (pyannote) + detecção de idioma (Whisper)│
    │  3 ASR por segmento (uma fala por locutor/janela)      │
    │  4 VoiceResolver: embedding + speakerMap → Character   │
    │    ├─ ArenaVoiceClient.createVoice (1× por personagem) │
    │    └─ VoiceCreator.appendMixedVoice (offline)          │
    │  5 MT VoxNexus → pt_BR                                 │
    │  6 TTS (Arena voice_id ou Supertonic sid) + time-fit   │
    │  7 Mix in-place com ducking (0.18×) + soft clip        │
    │  8 muxIntoVideo (ffmpeg/engine → MP4) + VideoRecord    │
    └─────────────────────────────────────────────────────────┘
```

**Módulos principais**
- `app/src/main/java/com/dubbr/app/MainActivity.kt` — UI de 3 abas e orquestração.
- `data/ProjectStore.kt` — projetos, vídeos, personagens, export/import.
- `data/SettingsStore.kt` — configurações e credenciais locais.
- `data/VideoFetcher.kt` — download e validação de links.
- `pipeline/DubbingPipeline.kt` — pipeline completo.
- `pipeline/ArenaVoiceClient.kt` — contrato HTTP com arena.ai.
- `pipeline/SeriesStore.kt` / `VoiceCreator.kt` — persistência e criação de vozes offline.
- `pipeline/AudioUtils.kt` / `Pcm16kStream.kt` — áudio streaming e mix.
- `pipeline/Engines.kt` / `ModelManager.kt` — ciclo de vida dos motores sherpa-onnx e download de bundles.

---

## 3. Fluxo detalhado de dublagem

1. **Preflight de memória**: mede duração, calcula orçamento (`1,25× sinal + 180 MB`) e aborta com mensagem clara se não couber. Extração `Pcm16kStream` tem teto rígido (32M floats / 128 MB padrão).
2. **Decodificação**: vídeo → 16 kHz mono float, por chunks.
3. **Idioma de origem**: `SettingsStore.sourceLanguage` (se preenchido) ou sonda de 20 s via Whisper.
4. **Diarização**: segmenta falas por locutor (`OfflineSpeakerDiarizationSegment`), libera motor em seguida.
5. **ASR por segmento**: janela exata de cada fala → texto + `speaker` + timestamp. Isso evita texto de dois locutores misturado na mesma linha.
6. **Personagens e vozes permanentes** (detalhe na seção 4).
7. **Tradução**: cada linha → `por_Latn` (PT-BR), com fallback de idioma quando a detecção falha.
8. **Síntese + mix**:
   - Se `character.provider == "arena"` → `ArenaVoiceClient.synthesize(voice_id, texto)`; converte PCM/WAV para 16 kHz.
   - Senão → `OfflineTts.generateWithConfig(sid, lang="pt")`.
   - `AudioUtils.resampleFloats` encaixa a fala exatamente na janela original (`start..end`), nunca invadindo a cena seguinte.
   - `mixLineInto` faz ducking do original (0,18×) e sobrepõe a voz dublada; `softClip` evita distorção; `muxIntoVideo` exporta MP4 mantendo a trilha de vídeo original.
9. **Registro**: grava `VideoRecord` (com `speakerMap`) no projeto e salva o JSON.

---

## 4. Estratégia de vozes permanentes e continuidade

### 4.1 Identidade da voz

Cada personagem é um `CharacterProfile` dentro de um projeto:

```json
{
  "id": "c1",
  "name": "Personagem 1 (F)",
  "gender": "F",
  "provider": "arena",
  "arenaVoiceId": "voice_01J...",
  "sid": -1,
  "weights": {},
  "embedding": [0.012, -0.031, "..."],
  "label": "Voz feminina jovem, calma",
  "createdAt": 1766592000000,
  "locked": true
}
```

- `locked: true` **trava** a identidade: nenhum estágio do pipeline recria, reembaralha ou reatribui a voz de um `id` existente.
- No modo **Arena.ai**, `arenaVoiceId` é o identificador permanente devolvido pela API; todas as falas daquele personagem (neste vídeo e nos próximos) usam o **mesmo** ID.
- No modo **Offline**, `sid` aponta para uma voz sintética criada por mistura ponderada de vozes base Supertonic (`VoiceCreator.appendMixedVoice`) e guardada no `*.bin` do projeto.

### 4.2 Regras de correspondência (quem é quem)

Para cada linha transcrita:
1. Calcula-se o embedding do locutor (WeSpeaker) na janela da fala.
2. Compara-se por **similaridade de cosseno** com os embeddings dos personagens já registrados; limiar `0.55`.
3. **Se `continuation == true` e a similaridade não alcançar o limiar**, usa-se o `speakerMap` do último vídeo do projeto (`"0" -> "c1"`, `"1" -> "c2"`), porque a diarização pode numerar locutores de forma diferente entre episódios.
4. **Match** → reutiliza o `CharacterProfile` existente, sem tocar na voz. Atualiza apenas o embedding de referência se ele estava vazio.
5. **Sem match** → cria **um novo personagem e uma nova voz**. Em continuação, isso acontece somente para locutores **que não existiam no projeto anterior** (conforme solicitado: "só dos personagens anteriores" mantêm as vozes anteriores).

### 4.3 Modos de provedor (Ajustes)

| Modo | Criação de voz | Síntese | Comportamento |
|---|---|---|---|
| **Automático** (padrão) | Arena.ai se endpoint+chave válidos; senão offline | Arena se `arenaVoiceId`; senão Supertonic | Melhor experiência com chave; funciona sem chave |
| **Arena.ai** | Sempre POST `/v1/voices` | Sempre POST `/v1/audio/speech` | Falha explicitamente se não configurado (sem surpresa de voz trocada) |
| **100% Offline** | Mistura Supertonic no aparelho | Supertonic no aparelho | Sem internet após baixar os modelos |

> **Importante:** o modo Arena.ai controla **a identidade e a síntese das vozes**. O reconhecimento de fala, diarização e tradução continuam rodando nos modelos locais (sherpa-onnx) nesta versão; por isso os bundles de modelos ainda são baixados no primeiro uso.

---

## 5. Entrada por arquivo e por link

- **Arquivo**: botão *Escolher vídeo do aparelho* (`video/*`) ou compartilhar um vídeo para o Dubbr (`ACTION_VIEW`, `video/*`). A permissão URI é persistida quando o provedor permite.
- **Link**: campos *Link do vídeo* + *Baixar e usar este link*.
  - Aceita apenas `http://` e `https://`.
  - Segue até 5 redirecionamentos, limita o download a **500 MB**, rejeita `text/html` (página em vez de arquivo) e reaproveita downloads anteriores por hash da URL.
  - **Links diretos** (`.mp4`, `.mkv`, `.webm`, `.mov`, `.m4v`) funcionam sem configuração.
  - **Plataformas** (YouTube, TikTok, Instagram): configurar em Ajustes um *resolvedor yt-dlp* (`GET {resolver}/resolve?url=...` → `{"url": "https://.../video.mp4"}`). O plano de infraestrutura para esse resolvedor está na seção 12.

---

## 6. Aba Projetos (organização)

Cada **projeto** agrupa todos os vídeos de uma série/pessoa e a biblioteca de vozes dos personagens:

- **Lista de projetos**: cards com nome, quantidade de vídeos, quantidade de personagens/vozes e provedor; ordenados por atualização mais recente.
- **Abrir projeto**: mostra (a) *Personagens e vozes permanentes* (com origem Arena.ai/Offline e ID travado) e (b) *Vídeos dublados* (título, tipo de entrada, idioma, nº de falas e personagens).
- **Continuar**: leva à aba Dublar com o projeto selecionado e *Continuar vídeo* marcado → herda as vozes exatas.
- **Novo projeto**, **Exportar JSON**, **Importar JSON** (backup completo e portátil no formato `data/schema/project.schema.json`).
- **Excluir projeto**: remove JSON, `.bin` de vozes e desvincula o projeto da lista.

Formato de arquivo: `filesDir/series/<slug>.json` (compatível com projetos v0.1.x/v0.2.x, que guardavam apenas `characters`).

---

## 7. Dados versionados no GitHub

O repositório `Flow77777/Dubbr` é a fonte de verdade do código, do plano e dos metadados:

```
data/
├── versions.json                     # catálogo de releases APK (versionName, versionCode, sha256)
├── providers.json                    # catálogo de provedores (Arena.ai, Offline, MT, resolvedor)
├── roadmap.json                      # roadmap estruturado por versão
├── schema/project.schema.json        # JSON Schema do arquivo de projeto
├── schema/voice-profile.schema.json  # JSON Schema do perfil de voz permanente
└── backups/                          # backups opcionais enviados pelo app (GitHub Contents API)
docs/
├── PLANO_COMPLETO.md                 # este documento
├── ARENA_API.md                      # contrato HTTP esperado pelo ArenaVoiceClient
├── PROJETOS.md                       # guia de uso da aba Projetos
└── MODELS.md                         # modelos, licenças e atribuições
```

**Sincronização a partir do app (Ajustes → Dados no GitHub):** informando `dono/repo` e um token com escopo `repo`, o app publica `data/backups/dubbr-projects-<timestamp>.json` com todos os projetos e vozes (sem credenciais da API de voz). O token fica apenas no aparelho.

---

## 8. Versionamento e publicação dos APKs

1. `app/build.gradle.kts` define `versionCode` (inteiro crescente) e `versionName` (SemVer `MAJOR.MINOR.PATCH`).
2. `CHANGELOG.md` registra cada versão com o mesmo `v<versionName>`.
3. `.github/workflows/build-apk.yml` (`workflow_dispatch`, execução explícita):
   - compila o AAR nativo sherpa-onnx (ASR, diarização, embeddings, MT, TTS) e o APK;
   - roda os testes JVM antes de empacotar;
   - renomeia o APK para **`Dubbr-v<versionName>.apk`**, calcula SHA-256 e gera `release-version.json`;
   - publica o **GitHub Release `v<versionName>`** com o APK, o arquivo de versão e as notas da versão.
4. `data/versions.json` é atualizado no repositório com os metadados de cada release publicada.

**Como publicar uma nova versão**
```bash
# 1) incrementar versionCode/versionName em app/build.gradle.kts
# 2) atualizar CHANGELOG.md e data/versions.json
git push origin arena/f303d3d8-dubbr
gh workflow run "Build Dubbr APK" --ref arena/f303d3d8-dubbr
gh run watch
```
**Histórico de versões:** `v0.1.0` (pipeline offline inicial) → `v0.2.0`..`v0.2.5` (testes, correções de OOM, streaming mix, preflight honesto) → **`v1.0.0` (aba Projetos, link de vídeo, vozes Arena.ai, continuidade, releases versionadas)**.

---

## 9. Segurança, privacidade e licenças

- Nenhuma credencial é embutida no APK; a chave Arena.ai e o token GitHub são locais (SharedPreferences) e nunca viram asset de release.
- O processamento de áudio (ASR, diarização, tradução, vozes offline, mix) ocorre **no dispositivo**. Com Arena.ai ativado, apenas o texto da fala e o `voice_id` do personagem vão ao endpoint configurado.
- Validação de URL: somente HTTP(S), sem `file://`, com limite de tamanho e checagem de `Content-Type`.
- Modelos redistribuídos conforme `LICENSE`, `NOTICE` e `docs/MODELS.md` (sherpa-onnx / Whisper / WeSpeaker / pyannote / Supertonic / VoxNexus; termos da Google Gemma para os pesos de MT).

---

## 10. Qualidade e testes

- **Unitários JVM** (`app/src/test/`): `AudioUtils`, `Wav`, `ModelManifest`, `ModelManager`, `Pcm16kStream`, guard de memória. Rodam no CI antes do APK.
- **E2E em vídeo real** (`tools/real_pipeline_test.py` + workflow `e2e-real-test`): gera vídeo com 2 atores e executa o pipeline inteiro fora do Android, validando diarização, ASR, tradução, vozes e mix.
- **Checklist de aceitação da v1.0.0**:
  - [x] Enviar arquivo de vídeo e dublar para PT-BR
  - [x] Colar link direto e dublar
  - [x] Criar projeto e ver personagens/vozes na aba Projetos
  - [x] Marcar "Continuar vídeo" e confirmar que as vozes anteriores são idênticas
  - [x] Configurar Arena.ai e confirmar que um `voice_id` é criado uma única vez por personagem
  - [x] APK `Dubbr-v1.0.0.apk` disponível no GitHub Release `v1.0.0` com SHA-256

---

## 11. O que mais vale colocar no aplicativo (roadmap)

| Versão | Melhorias planejadas | Valor para o usuário |
|---|---|---|
| **v1.1** | Renomear/apelidar personagens e editar descrição da voz; ouvir prévia de cada voz na aba Projetos; player integrado com legendas PT-BR; escolha de velocidade/entonação por personagem | Controle criativo e conferência rápida |
| **v1.2** | Editor de transcrição/tradução antes de sintetizar (corrigir nomes e gírias); aplicar "mesma voz" manualmente a dois locutores; modo de fala somente (sem música de fundo) | Qualidade de dublagem |
| **v1.3** | Sincronização labial (lip-sync) leve e ajuste fino de timings; batch de vários vídeos no mesmo projeto; sincronização bidirecional de projetos com GitHub | Produção em série |
| **v1.4** | Escolha de idioma de destino além de PT-BR (com PT-BR padrão); legendas embutidas (SRT/CC); atalho "Compartilhar vídeo dublado" | Versatilidade |
| **v2.0** | Assinatura de release (keystore própria via Secrets) + AAB para Play Store; resolvedor yt-dlp hospedado (Cloudflare Worker / VPS) com fila; cache de vozes na nuvem; telemetria **opt-in**; suporte a tablets e acessibilidade (TalkBack, fontes grandes) | Distribuição ampla e escala |

**Extras de engenharia recomendados:**
- `actions/cache` para o AAR nativo e acelerar builds de correção rápida.
- Compression e limpeza de arquivos temporários (`inputs/`, `arena_cache/`).
- Ciência de dados de desempenho: duração média por minuto de vídeo e taxa de fallback de API.
- Teste de regressão de identidade de voz: dado o mesmo `project.json`, duas execuções devem produzir os mesmos `voice_id`/`sid`.

---

## 12. Riscos e limitações honestas

1. **API do arena.ai**: o contrato HTTP (`/v1/voices`, `/v1/audio/speech`) é configurável e documentado em `docs/ARENA_API.md`; se o formato oficial da conta do usuário divergir, basta ajustar `arenaBaseUrl`/modelo ou adaptar `ArenaVoiceClient` sem mudar o pipeline. Sem chave, o app usa vozes offline.
2. **Clonagem de ator real**: as vozes offline são *inventadas e consistentes* por personagem (mistura de bases Supertonic), **não** clonagem do ator original; a clonagem fiel depende do serviço de voz configurado (Arena.ai).
3. **Qualidade de ASR/MT**: Whisper base + VoxNexus 0.6B são bons, mas não equivalem a um estúdio em áudio muito ruidoso; o editor de transcrição do roadmap resolve isso.
4. **Links de plataformas**: exigem resolvedor yt-dlp externo por restrições dos sites e Termos de Serviço; links diretos funcionam nativamente.
5. **Assinatura do APK**: o CI produz build `debug` instalável (não assinado com keystore de release). A v2.0 adiciona keystore gerenciada por GitHub Secrets.
6. **Memória**: vídeos muito longos podem exceder a RAM do aparelho; o preflight avisa antes de começar.

---

## 13. Comandos rápidos

```bash
# Estado do repositório
git status -sb
gh release list
cat data/versions.json

# Compilar e publicar nova versão
gh workflow run "Build Dubbr APK" --ref arena/f303d3d8-dubbr
gh run watch

# Baixar o APK mais recente
gh release download v1.0.0 -p 'Dubbr-v1.0.0.apk'
```
