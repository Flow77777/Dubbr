# Contrato HTTP do provedor de vozes arena.ai

O Dubbr não embute credenciais. Em **Ajustes**, o usuário informa:
- **Endpoint HTTPS** (`ArenaConfig.baseUrl`, padrão `https://arena.ai/api`)
- **Chave de API** (`Authorization: Bearer <chave>`)
- **Modelo TTS** (`arenaTtsModel`, padrão `arena-voice-v1`)

O cliente fica em `app/src/main/java/com/dubbr/app/pipeline/ArenaVoiceClient.kt`.

## 1. Criar voz permanente do personagem — `POST {baseUrl}/v1/voices`

Uma única vez por personagem novo. O ID retornado é salvo em `CharacterProfile.arenaVoiceId` com `locked = true` e **reutilizado em todas as falas e continuações**.

Request:
```json
{
  "name": "Minha Série T1 — Personagem 1 (F)",
  "gender": "F",
  "description": "Personagem de dublagem em português do Brasil",
  "language": "pt-BR",
  "style": "character_dubbing",
  "persistent": true
}
```
Response (200):
```json
{ "voice_id": "voice_01J...", "name": "...", "gender": "F" }
```
São aceitos `voice_id` ou `id`. Se o servidor não devolver um ID, o Dubbr falha explicitamente no modo **Arena.ai** e usa fallback offline no modo **Automático**.

## 2. Sintetizar fala com a voz fixa — `POST {baseUrl}/v1/audio/speech`

Request:
```json
{
  "model": "arena-voice-v1",
  "voice": "voice_01J...",
  "input": "Texto já traduzido para português do Brasil.",
  "language": "pt-BR",
  "response_format": "wav"
}
```
Response: `audio/wav` (RIFF/WAVE PCM16) **ou** PCM16 little-endian bruto com header opcional `X-Sample-Rate`. O app converte para 16 kHz e encaixa o áudio na janela de tempo original da fala.

## 3. Teste de conexão — `GET {baseUrl}/v1/voices`

Usado pelo botão *Testar conexão Arena.ai* em Ajustes, antes de iniciar uma dublagem longa.

## 4. Adaptação a outros provedores

Se a conta do usuário usar outro caminho ou envelope JSON, altere apenas `ArenaVoiceClient` (métodos `createVoice`, `synthesize`, `testConnection`). O restante do aplicativo depende somente de `ArenaConfig` e de `CharacterProfile.arenaVoiceId`, portanto a troca de provedor não afeta a continuidade das vozes nem os projetos já salvos.
