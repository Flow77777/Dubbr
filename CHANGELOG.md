# Changelog

Versões publicadas no GitHub Releases como `v<versionName>`, com APK
`Dubbr-v<versionName>.apk`, `release-version.json` e SHA-256.

## v2.0.1 — Limpeza final (zero referências a API)

- Removidos os campos residuais `provider`/`arenaVoiceId` do `CharacterProfile` e do schema de voz: o projeto e o APK não contêm nenhuma referência a API externa.

## v2.0.0 — Reconstrução local (somente arquivo, sem API, essência AutoDub)

- **Somente arquivo de vídeo**: removidos o modo de link, `VideoFetcher`, resolvedor e campos de URL. Única entrada: escolher arquivo ou compartilhar vídeo.
- **Zero API / zero chave**: removidos `ArenaVoiceClient`, endpoint/chave/modelo, teste de conexão e sincronização por token. Tudo roda offline com sherpa-onnx (Whisper + pyannote/WeSpeaker + VoxNexus MT + Supertonic TTS).
- **Essência do `autodub.crx` (arquivo enviado ao GitHub)**: `assets/autodub.crx` preservado, ícones extraídos para o APK e o site, strings pt-BR de referência e padrões replicados — velocidade **1,5x**, volume **100%**, áudio original **abaixado 25%**, legendas **bilíngues/só tradução/ocultas**, tamanho da legenda, transcrição ao lado e voz inicial **Feminina/Masculina**.
- **Legendas e transcrição**: o pipeline agora gera `.srt` no modo escolhido e devolve a transcrição traduzida; o app permite abrir/compartilhar o vídeo dublado e abrir o `.srt`.
- **Mix configurável**: `AudioUtils.mixLineInto` aceita `duckGain` e `dubGain`; voz sintetizada com `speed = 1,5x` para manter o ritmo.
- **Vozes permanentes e continuação mantidas**: `sid` travado por personagem, `speakerMap`, aba Projetos e export/import JSON sem credenciais.
- **Site (`web/`)**: protótipo estático com a mesma interface, entrada só por arquivo, Web Speech API pt-BR (sem chave), importação de `.srt`, ajustes AutoDub e projetos JSON.
- **APK menor e build mais rápido**: apenas `arm64-v8a` + `armeabi-v7a`; release `v2.0.0` (`versionCode 9`).


## v1.0.0 — Projetos, link de vídeo e vozes permanentes via arena.ai

- **Aba Projetos**: cada projeto mantém separados seus vídeos dublados e a biblioteca de personagens/vozes permanentes; abrir detalhe, criar, excluir, exportar/importar JSON e sincronização opcional com o GitHub (`data/backups/`).
- **Duas opções de entrada**: enviar arquivo de vídeo (galeria/compartilhar) **ou** colar link HTTP(S) com download validado, limite de 500 MB e resolvedor yt-dlp opcional para plataformas.
- **Vozes próprias por personagem com a API do arena.ai**: `ArenaVoiceClient` cria um `voice_id` permanente uma única vez por personagem (configurável em Ajustes), com modo *Automático*, *Arena.ai* e *100% Offline*.
- **Continuidade de vozes ("Continuar vídeo")**: herda os personagens e o `speakerMap` do projeto anterior; personagens reconhecidos mantêm exatamente a mesma voz (`locked = true`), e somente locutores inéditos ganham voz nova.
- **Dados versionados no GitHub**: `data/versions.json`, `data/providers.json`, `data/roadmap.json` e JSON Schemas de projeto e perfil de voz; `docs/PLANO_COMPLETO.md`, `docs/ARENA_API.md`, `docs/PROJETOS.md`.
- **Release versionada**: o workflow passa a nomear o APK `Dubbr-v1.0.0.apk`, publicar `release-version.json` (versionName, versionCode, SHA-256, tamanho, build e commit) e notas completas na tag `v1.0.0`.

## v0.2.5 — biblioteca honest mais frouxa para o mix streaming

- Orçamento honest novo (1.25× sinal + 180 MB) para o pipeline com mix streaming —
  o v0.2.4 conservava 1.5× sinal + 180 MB, desenhado para o pipeline antigo com
  clips retidos, o que bloqueava vídeos legítimos em celulares com memória livre.
- Nem a mensagem nem a preflight falham: o vídeo agora é dublado em mais casos
  e continua bloqueando quando realmente não cabe.

## v0.2.4 — fixes the in-app "Memória insuficiente" OOM path + honest memory budget

- **Mix streaming (streaming mix):** each TTS line is ducked/overlaid into the
  16 kHz signal in place and dropped immediately — nothing is retained across
  the TTS loop. The pipeline no longer holds a `clips` list of ~1x signal for
  the whole run; peak memory = one signal + resident engines. `buildMix` is
  kept as a pure helper (identical semantics, used by the e2e harness mirror).
- **Extract can't OOM opaquely:** `Pcm16kStream` has a hard cap (32M floats /
  128 MB default, injectable for tests). Hitting the cap throws
  `PreflightException` with a clear, actionable message instead of a raw
  OutOfMemoryError. The pre-sized FloatArray is also wrapped: a failed
  pre-allocation throws `PreflightException` (raw cause logged, not shown).
- **Extract catches OOM honestly:** any OutOfMemoryError inside
  `extractMono16k` is converted to an honest, actionable preflight abort
  ("Memória insuficiente ao extrair o áudio deste vídeo..."), keeping the raw
  cause in the log for diagnosis.
- **Preflight is honest:** `estimateRequiredBytes` keeps the 1.5x signal + 180 MB
  budget (documented as deliberately conservative) and the guard proceeds via
  the bounded extract when availMem cannot be read — instead of pretending the
  video fits.
- **Typed preflight aborts:** `PreflightException` renders verbatim with no
  "Falha: ..." prefix; unexpected errors keep the generic "Falha: ..." message
  and real OOMs keep the friendly headline + underlying allocation reason.
- Unit tests: streaming-mix parity (streaming vs buildMix bit-identical),
  mixLineInto duck/overlay/pad/trim/clamps, softClip, the hard cap, and the
  honest-budget guard math.


## v0.2.3 — engines released per stage + honest preflight + real-video e2e test

- Cada engine (ASR, diarizer, speaker extractor, translator, TTS) é liberado
  logo que o estágio associado termina — no pico de memória só ficam residentes
  1-2 engines por vez, em vez de todos ao longo do pipeline.
- Preflight honesto: `1.5x sinal (16k mono) + 180 MB` de engines/slack (o cálculo
  anterior de `2x + 80 MB` subestimava os engines residentes).
- Output pré-alocado em Pcm16kStream com teto (32M floats) para durations
  desconhecidas não explodirem a alocação inicial; testes de pre-size.
- Teste real de vídeo: `tools/real_pipeline_test.py` + workflow `e2e-real-test` —
  gera um vídeo real (2 atores, fala sintetizada com o próprio Supertonic) e
  roda o pipeline inteiro contra a engine sherpa-onnx e os mesmos bundles de
  modelos que o app baixa no primeiro run. Usa ffmpeg/ffprobe — não depende de
  dispositivo Android.
- Fix ASR: o bundle whisper não carregava `base-tokens.txt` — a tabela de
  símbolos do whisper ficava vazia e todo decode voltava texto vazio (nenhuma
  linha). O bundle (`build-models.yml`) agora inclui o `base-tokens.txt`, o
  manager exige o arquivo e o app/harness o passam ao engine.

## v0.2.2 — OOM real fix: streaming output pre-size + in-place mix + streaming export

- `Pcm16kStream` pré-aloca a saída (~64 KB/s) a partir da duração do vídeo — sem realocar em doubling e sem cópia final desnecessária.
- `buildMix` muta o buffer do áudio original in-place (em vez de copiar o signal inteiro).
- `muxIntoVideo` codifica o mix diretamente a partir do FloatArray em blocos de 2048 amostras — sem materializar um ShortArray de tamanho total.
- O guard de pré-voo espera a duração (quando conhecida) para o pre-size; quando desconhecida, loga aviso e segue.
- O handler de OutOfMemoryError agora loga a causa real (qual alocação falhou) para diagnóstico.

## v0.2.1 — correção de OOM no "Extraindo áudio" + preflight

- Decode de áudio agora é incremental ([Pcm16kStream](app/src/main/java/com/dubbr/app/pipeline/Pcm16kStream.kt)):
  em vez de montar 100+ MB de `ArrayList<Short>` nativo + ShortArray + FloatArray, é processado
  por chunks e a saída final é 16000 Hz mono — mesma saída bit-a-bit (testada contra a implementação antiga).
- Preflight antes de começar: mede a duração do vídeo e avalia se ele cabe no espaço livre
  (áudio + mix + slack). Se não couber, aborta com mensagem clara em vez de estourar no meio do trabalho.
- `OutOfMemoryError` capturado e mostrado como mensagem amigável (vídeo longo / dispositivo com pouca RAM).
- `Engines.tts` rebuild: null antes de release (evita retornar engine liberado se a construção falhar).
- Testes unitários: equivalência de streaming vs. referência, preflight OOM guard.

## v0.2.0 — testes + melhorias de carregamento (anterior)

- UI de carregamento melhorada: linha de status, barra material3, log limitado a 60 linhas com auto-scroll, log só de marcos.
- Download de modelos mais robusto: redirecionamentos manuais, timeouts de 60 s, download atômico (`.part` → rename), falha explícita com mensagem do bundle.
- Testes unitários JVM (dados puros de `AudioUtils`, `Wav`, `ModelManifest`, `ModelManager`) — CI roda antes do build do APK.

## v0.1.0 — primeira versão

- APK inicial com pipeline completo de dublagem offline (ASR Whisper + diarização + MT + TTS + mix + mux).
- Releases históricas: `apk-build-12` (v0.1.0, 1º APK), `apk-build-14` (v0.1.0 com melhorias de UI de carregamento).
