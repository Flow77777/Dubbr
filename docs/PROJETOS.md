# Guia: aba Projetos e continuidade de vozes

## Criar e dublar um projeto
1. Na aba **Dublar**, escolha **Enviar vídeo** (arquivo do aparelho ou compartilhar) ou **Link do vídeo** (cole URL e toque em *Baixar e usar este link*).
2. Informe o **Nome do projeto** (ex.: `Minha Série T1`).
3. Deixe **Continuar vídeo** desmarcado na primeira vez: o app identifica os locutores e cria **uma voz permanente para cada personagem**.
4. Toque em **Dublar vídeo para Português (Brasil)**.
5. Acompanhe o progresso e toque em **Abrir vídeo dublado** ao concluir.

## Continuar um vídeo mantendo as mesmas vozes
1. Na aba **Projetos**, abra o projeto desejado e confira a lista *Personagens e vozes permanentes*; ou toque diretamente em **Continuar** no card do projeto.
2. Na aba **Dublar**, confirme que **Continuar vídeo** está marcado e que o *Projeto anterior* correto está selecionado.
3. Envie o novo vídeo/link e dublique.

**O que acontece com as vozes:**
- Personagens reconhecidos (por embedding de voz ou pelo mapa do locutor do vídeo anterior) **mantêm exatamente o mesmo `voice_id` da Arena.ai ou o mesmo `sid` offline** — a voz não é recriada nem reembaralhada.
- Apenas locutores **novos**, que não correspondem a nenhum personagem anterior do projeto, recebem uma voz nova.
- Outros projetos não compartilham vozes: cada projeto tem sua própria biblioteca de personagens.

## Backup e dados no GitHub
- **Exportar JSON** / **Importar JSON** na aba Projetos: arquivo portátil com todos os projetos, vídeos, personagens e IDs de voz (sem chaves de API).
- **Ajustes → Dados no GitHub**: informe `dono/repo`, token com escopo `repo` e toque em *Enviar dados dos projetos ao GitHub* para publicar um snapshot em `data/backups/`.
