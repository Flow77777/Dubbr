# Guia: como usar o Dubbr v2.0.0

## 1. Dublar um vídeo (somente arquivo)
1. Toque em **Escolher vídeo do aparelho** (ou compartilhe um vídeo para o Dubbr pela galeria).
2. Informe o **Nome do projeto** (ex.: `Minha Série T1`).
3. Na primeira vez, deixe **Continuar vídeo** desmarcado: o app identifica os locutores e cria **uma voz fixa por personagem**, 100% offline.
4. Toque em **Dublar vídeo para Português (Brasil)**.
5. Ao terminar: **Abrir vídeo dublado**, **Compartilhar** ou **Abrir legendas (.srt)**. A *Transcrição traduzida* aparece na tela.

## 2. Ajustes (padrões do AutoDub)
- **Velocidade da dublagem:** 1,5x por padrão (mantém o ritmo do vídeo).
- **Volume da dublagem:** 100%.
- **Áudio original:** Abaixado durante a dublagem (25%) / Sem alteração / Silenciado.
- **Legendas (.srt):** Tradução + original (bilíngue) / Só tradução / Oculta.
- **Tamanho da legenda** e **Mostrar transcrição traduzida ao lado**.
- **Voz do primeiro personagem:** Feminina ou Masculina; os demais alternam, e cada voz fica travada no projeto.
- **Idioma origem:** vazio = detectar automaticamente (qualquer idioma suportado → PT-BR).

## 3. Continuar vídeo (mesmas vozes)
Na aba **Projetos**, toque em **Continuar** no card do projeto (ou marque *Continuar vídeo* e selecione o projeto anterior na aba Dublar). Envie o novo arquivo:
- Personagens reconhecidos mantêm **exatamente a mesma voz** (`sid` travado) — nunca é recriada.
- Apenas locutores inéditos recebem voz nova.
- Cada projeto tem sua própria biblioteca de personagens; projetos diferentes não compartilham vozes.

## 4. Backup
**Exportar JSON** / **Importar JSON** na aba Projetos salva todos os projetos, vídeos, personagens e vozes permanentes — sem nenhuma chave ou credencial.

## 5. Modelos e privacidade
Na primeira execução o app baixa os bundles de modelos locais (~0,7 GB); depois disso funciona sem internet. Nenhum vídeo, áudio ou texto sai do aparelho: **não existe API, chave, conta ou servidor**.
