# Histórico do PT2VHF SDR Tool

## 0.12.1-alpha (01/01/2027)

- Correção: tocar em **SSTV RX** parecia não fazer nada, porque o painel abria abaixo da parte visível da tela. Agora a tela rola até ele e o botão fica destacado.
- Um toque em **SSTV RX** já liga a recepção e começa a escutar a fonte selecionada. O painel mostra a frequência e o modo em escuta, ou por que a recepção não começou.
- Correção: a escuta do SSTV podia ser interrompida quando o driver USB abria o dongle. Ela também volta sozinha ao religar a recepção com o painel aberto.
- A tela não se apaga enquanto o SSTV está na escuta.

## 0.12.0-alpha (25/12/2026)

- **Replay completo**: a gravação IQ reabre como se fosse ao vivo, agora com linha do tempo, horário original, pausa, salto para qualquer ponto e repetição opcional.
- A gravação IQ continua quando a faixa recebida muda, e a reprodução segue a frequência central de cada trecho.
- Gravações IQ sem o limite de 4 GB, em 8 bits (metade do tamanho) ou 16, com a estimativa de quanto cabe no aparelho.
- Uma falha curta do armazenamento não encerra mais a gravação IQ, e o que já foi gravado se aproveita mesmo se o app for encerrado no meio.
- O formato é o mesmo do app para PC a partir da 1.0.20: grave em um e abra no outro.

## 0.11.0-alpha (25/12/2026)

- Modo **AUTO**: a cada nova sintonia, analisa o sinal por 2,5 s, reconhece NFM, WFM, AM, USB, LSB ou CW e ajusta o modo, o filtro e, se preciso, a sintonia. Sem um sinal que dê certeza, o modo atual continua e a análise se repete.
- Tocar em **AUTO** de novo refaz a análise. Escolher um modo desliga o Auto, e durante o scanner ele fica em pausa.

## 0.10.0-alpha (25/12/2026)

- **Gravar**: áudio ou toda a faixa IQ recebida, em WAV, na pasta Download/PT2VHF SDR (no Android 9, na pasta do app). A frequência central vai no nome do arquivo.
- **Arquivo WAV IQ** como fonte, de 8 e 16 bits ou float de 32, com qualquer taxa de 8 kS/s a 10 MS/s. A frequência central é lida do nome do arquivo, ou perguntada.
- **Decodificar**: pacotes APRS com posição, velocidade e altitude, dígitos DTMF e subtom CTCSS, pelo rádio ou pelo microfone.
- **Ruído**, **Notch** e **Equalizador** no áudio recebido.
- Memórias: importar e exportar o CSV do CHIRP.
- A tela de abertura mostra, ao lado do número, a data em que a versão foi gerada.

## 0.9.0-alpha

- **Scanner** pergunta o que varrer: a banda atual, uma faixa digitada de X a Y MHz, as memórias salvas ou os 22 canais FRS. Em memórias e FRS, cada canal usa o próprio modo e filtro, e o nome aparece no resultado.
- Correção: o scanner ficava preso em portadoras fixas, como as que o próprio dongle gera. Agora elas aparecem na lista, e a varredura segue.
- Correção: ao trocar de trecho, o IQ atrasado do dongle era lido como se fosse do trecho novo.
- Sinais mais fracos são detectados.
- Botão **Ignorar**, para não parar mais em um sinal durante a varredura, e **Varrer** na lista dos canais FRS.

## 0.8.0-alpha

- **Scanner** refeito: percorre a banda inteira, para em cada sinal e segue quando ele some. Também pode só listar os sinais, e tocar em um deles o sintoniza. Antes ele olhava apenas a janela visível e exigia sinais muito fortes.
- Gestos do gráfico refeitos: a pinça aceita os dedos bem próximos, o arraste funciona mesmo inclinado ou sem zoom, e passar da borda recebe a faixa vizinha sem mexer no VFO. O waterfall não se apaga mais na troca de faixa.
- **Cores**: sete paletas, brilho e contraste do waterfall, com ajuste automático ligado de início.
- Squelch **Automático**, que acompanha o ruído do canal.
- Bandas de 433 MHz e 915 MHz.
- Em HF, o modo passa sozinho para o da banda: LSB até 40 m e USB acima. O modo escolhido à mão vale enquanto a sintonia continua na mesma banda.
- Categoria **FRS** nas memórias, com os 22 canais prontos.
- Auto sintonia também em USB e LSB.

## 0.7.0-alpha

- Seletor com 21 bandas, com modo, filtro e passo próprios e a última frequência de cada uma.
- Modos DSB e RAW, e escolha da largura do filtro em cada modo.
- Passo de sintonia de 10 Hz a 100 kHz, ou automático conforme a banda. Na aviação, 8,33 kHz sem erro acumulado.
- VFO A/B.
- Memórias com nome, para salvar, sintonizar e excluir.
- Ganho automático em AM, USB, LSB, CW, DSB e RAW.
- Filtros mais íngremes em SSB e nas larguras menores.
- Correção: o toque no gráfico respeita os canais da aviação e do PX.

## 0.6.2-alpha

- Atualização pelo Google Play ao abrir o app: se houver versão nova, o Play a oferece e instala ali mesmo. Não interrompe a recepção e, se recusada, só volta na próxima abertura.
- Versão exibida na tela de abertura.
- Confirmação antes de sair, pelo Voltar ou pelo **✕**.
- Microfone como fonte ao abrir sempre que não houver SDR conectado nem servidor `rtl_tcp` configurado, mesmo com o driver instalado ou com o USB escolhido da última vez.

## 0.6.1-alpha

- O **Voltar** do Android encerra a recepção e fecha o app, em vez de só minimizar.
- Botão **✕** no topo para fechar o app em qualquer aparelho, inclusive com navegação por gestos.

## 0.6.0-alpha

- Nome embaixo do ícone reduzido para **SDR**.
- Fonte **Microfone**: espectro e waterfall do áudio de 0 a 24 kHz, com nível, pico, marcador, zoom e scanner de tons. O som não é gravado nem reproduzido.
- Microfone como fonte inicial quando não há driver SDR instalado, dongle ligado nem servidor `rtl_tcp` configurado.
- Fonte escolhida e endereço do servidor `rtl_tcp` preservados ao fechar o app.
- SSTV pelo microfone junto com o espectro de áudio.
- Aviso quando o Android bloqueia o microfone e orientação quando a permissão é negada.

## 0.5.0-alpha

- Fonte RTL-SDR por USB OTG, pelo app SDR driver (`iqsrc://`), com escolha entre drivers instalados e atalho para o Google Play.
- Mensagens em português para dongle ausente, ocupado, sem permissão ou sem energia, e nome do dongle exibido ao conectar.
- Liberação do dongle ao desligar, ao sair do app e quando o áudio não é concedido.
- Folga de áudio ajustada às transferências do USB e preservada na troca de frequência.
- Identificador do app alterado para `com.pt2vhf.sdr`. A 0.4.0-alpha precisa ser desinstalada.
- Ícone adaptável e acesso à política de privacidade no app.
- GitHub Actions com testes, lint, APK, AAB conferido e emuladores de API 28 e 35.

## 0.4.0-alpha

- Recepção SSTV pelo áudio demodulado do SDR, pelo microfone Android e por WAV PCM16.
- Modos Robot 36, Robot 72, Martin M1 e M2, Scottie S1 e S2 e PD120 identificados pelo cabeçalho VIS.
- Visualização progressiva do quadro e exportação em PNG.
- Suíte para os sete modos, validação de paridade, quadros parciais, áudio WAV e IQ demodulado em NFM.

## 0.3.0-alpha

- Zoom por pinça no espectro e waterfall, arraste lateral e restauração da janela completa.
- Scanner da faixa visível e sintonia de um resultado por toque.
- Auto sintonia de portadoras próxima do VFO.
- Instrumentação Android de eventos multitoque e suíte de verificação estendida no PC.

## 0.2.0-alpha

- Receptor com simulador e fonte de rede `rtl_tcp`.
- Sintonia em MHz, espectro, waterfall, volume, squelch e nível em dBFS.
- Demodulação NFM, WFM, AM, USB, LSB e CW.
- Testes com áudio sintético, servidor local e emulador Android.

## 0.1.2-splash

- Tela de abertura PT2VHF com torre, satélite, horizonte terrestre, espectro e waterfall.
- Transição ao receptor após cinco segundos em primeiro plano.
