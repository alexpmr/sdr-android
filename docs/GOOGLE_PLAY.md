# Publicação no Google Play

O identificador do app é `com.pt2vhf.sdr`. Ele não pode mudar depois do primeiro envio.

## 1. Chave de upload (uma vez, no Windows)

Com JDK 17 e GitHub CLI autenticado, execute na raiz do repositório:

```
powershell -ExecutionPolicy Bypass -File scripts/setup_release_signing.ps1
```

O script cria `Documentos\PT2VHF\SdrTool-Signing\sdr-tool-upload.jks` e grava quatro segredos neste repositório. Guarde uma cópia da chave e da senha fora do computador. O Google guarda a chave que assina o app instalado (Play App Signing), e a chave de upload pode ser redefinida pelo Play Console se for perdida.

## 2. Gerar o AAB

No GitHub, abra **Actions → AAB assinado para o Google Play → Run workflow** e baixe o artefato `PT2VHF-SDR-Tool-Google-Play-AAB`. O fluxo roda os testes, assina o pacote e confere identificador, versão, API 36 e permissões com `scripts/check_bundle.sh`. Ele aparece na aba Actions depois que o arquivo estiver na `main`.

## 3. Criar o app no Play Console

| Campo | Resposta |
| --- | --- |
| Nome e idioma | PT2VHF SDR Tool, português (Brasil) |
| Tipo e preço | App, gratuito |
| Política de privacidade | `https://github.com/alexpmr/sdr-android/blob/main/docs/privacidade.md` |
| Acesso ao app | Tudo disponível sem login. Informe que o simulador permite testar sem dongle. |
| Anúncios | Não contém |
| Classificação de conteúdo | Utilitário, todas as respostas "não" |
| Público-alvo | 18 anos ou mais |
| Segurança dos dados | Não coleta e não compartilha dados. O áudio do microfone é processado no aparelho e não sai dele. |
| Apps governamentais, financeiros e de saúde | Não |
| Categoria | Ferramentas |

Os textos estão em [play-store/ficha-pt-BR.md](play-store/ficha-pt-BR.md). As imagens estão em [play-store](play-store): ícone de 512 px, gráfico de recursos e capturas de telefone.

Confira cada formulário no envio, porque o Google muda as perguntas.

## 4. Testes e produção

1. **Teste interno.** Envie o AAB em **Testar e lançar → Teste interno**, cadastre os e-mails e compartilhe o link. Aceita até 100 testadores.
2. **Teste fechado.** Contas pessoais criadas depois de 13/11/2023 precisam de pelo menos 12 testadores inscritos por 14 dias seguidos. [Regra do Google](https://support.google.com/googleplay/android-developer/answer/14151465)
3. **Produção.** Depois desse prazo, peça o acesso no painel do app. Deixe para quando o RTL-SDR estiver validado em celulares de verdade.

## 5. Cada nova versão

Aumente `versionCode` e `versionName` em `app/build.gradle`. O Play recusa um `versionCode` repetido.

Para enviar sem abrir o Play Console:

1. Escreva as novidades em `docs/play-store/novidades-pt-BR.txt` (até 500 caracteres) e mescle na `main`.
2. Anexe o AAB assinado ao rascunho de release `v<versão>`, com o nome `PT2VHF-SDR-Tool-<versão>.aab`.
3. Em **Actions → Enviar ao teste do Google Play**, escolha a faixa e informe o SHA-256 do arquivo.

O fluxo usa a conta de serviço `play-publisher`, do projeto `sdr-tool-play` no Google Cloud. O GitHub recebe um acesso temporário por OIDC, então não há arquivo de chave para guardar. O Google só aceita este repositório, na branch `main`. No Play Console, a conta vê este app e lança em faixas de teste. Ela não pode publicar em produção.
