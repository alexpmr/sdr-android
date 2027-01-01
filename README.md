# PT2VHF SDR Tool

Receptor SDR Android em versão alfa. A abertura apresenta a identidade PT2VHF com espectro e waterfall por cinco segundos em primeiro plano.

A versão em desenvolvimento é **0.12.1-alpha**. Consulte o [histórico de versões](CHANGELOG.md), o [plano de trabalho](docs/plano-de-trabalho.md) e os relatórios de teste [do receptor](docs/testes-0.2.0.md), [dos gestos e do scanner](docs/testes-0.3.0.md), [do SSTV](docs/testes-0.4.0-sstv.md), [do RTL-SDR por USB](docs/testes-0.5.0-usb.md) e [da análise de áudio](docs/testes-0.6.0-audio.md).

## Recepção

- **Microfone** mostra o espectro e o waterfall do som captado, de 0 a 24 kHz, com nível, tom mais forte e scanner de tons. Serve para analisar o áudio de um rádio próximo ou de uma entrada reconhecida pelo Android. É a fonte inicial quando não há SDR conectado nem servidor `rtl_tcp` configurado. O som não é gravado nem reproduzido. O toque no gráfico posiciona um marcador e **Ir ao pico** o leva ao tom mais forte.
- **Simulador** funciona sem rede nem hardware. Toque em **Ligar** e escolha um sinal na lista de demonstração para comparar NFM, WFM mono, AM, USB, LSB, CW e DSB.
- **RTL-SDR por USB (OTG)** usa o app gratuito [SDR driver](https://play.google.com/store/apps/details?id=marto.rtl_tcp_andro), da Signalware. Conecte o dongle com um cabo OTG, escolha a fonte, toque em **Ligar** e autorize o acesso USB. Se o driver não estiver instalado, o app abre a página dele. Ao desligar, o dongle é liberado para outros apps.
- **rtl_tcp** conecta ao endereço e à porta definidos no seletor de fonte. Selecione o servidor, volte ao painel e toque em **Ligar**. Use um servidor em rede confiável. A faixa sintonizável depende do dongle e do driver do servidor.
- **Bandas** traz 23 faixas do plano do app para PC, de 160 m a 23 cm, com FM, aviação, marítimo, PX, 433 MHz e 915 MHz. Cada uma volta à última frequência usada; tocar na banda atual leva ao ponto de partida dela. Em HF, o modo muda sozinho ao trocar de banda, e o escolhido à mão vale enquanto a sintonia continua nela.
- Os modos são NFM, WFM, AM, USB, LSB, CW, DSB e RAW. **Filtro** escolhe a largura, lembrada em cada modo, e **Passo** define o salto dos botões, de 10 Hz a 100 kHz. No automático, o passo é o da banda.
- **AUTO** detecta o modo do sinal sintonizado: analisa 2,5 s de IQ, reconhece NFM, WFM, AM, USB, LSB e CW pela largura, portadora, envoltória e harmônicos da voz, e ajusta também o filtro e a sintonia. Uma portadora sem modulação não muda o modo. Escolher um modo desliga o Auto.
- **VFO A/B** alterna entre duas sintonias, cada uma com frequência, modo e filtro. **Memórias** guarda frequências com nome e já traz alguns exemplos, além da categoria **FRS** com os 22 canais.
- Em AM, USB, LSB, CW, DSB e RAW o ganho automático iguala o volume de sinais fracos e fortes.
- Ajuste a frequência pelos botões, pela entrada em MHz ou tocando no espectro. O gráfico mostra os limites da captura, o canal demodulado e o histórico do waterfall.
- A pinça amplia o espectro e o waterfall juntos. Arraste na horizontal para percorrer a faixa; ao passar da borda, o receptor busca a região vizinha e o VFO fica onde está. **Zoom** restaura a visão completa e volta ao VFO.
- **Cores** abre as paletas, o brilho e o contraste do waterfall. Em **Automático**, eles acompanham o ruído e os sinais recebidos.
- **Scanner** pergunta o que varrer: a banda do VFO, uma faixa digitada, as memórias salvas ou os 22 canais FRS. Ele para em cada sinal e segue quando o sinal some; **Próximo sinal** adianta, **Ignorar** não para mais naquele sinal, e **Para nos sinais** alterna para só listar. Nas faixas, as portadoras fixas, como as do próprio dongle, aparecem na lista sem prender a varredura. Toque em um resultado para sintonizá-lo e encerrar a varredura. Na fonte Microfone, lista os tons da janela visível. **Auto sintonia** seleciona uma portadora perto do VFO ou o sinal mais forte da janela. Em USB e LSB a sintonia é aproximada, com ajuste fino pelo VFO.
- O nível do canal é relativo em dBFS. **SQL** regula o squelch, com opção automática. A recepção é encerrada ao sair da tela do app e pode ser ligada novamente. O **✕** no topo ou o Voltar do Android fecham o app, depois de uma confirmação; o gesto de ir para a tela inicial apenas o minimiza.
- Ao abrir, o app instalado pelo Google Play verifica se há versão nova e oferece a atualização. APK instalado à mão não recebe esse aviso.

- **Gravar** salva em WAV o áudio, depois do squelch e do tratamento e sem depender do volume, ou toda a faixa IQ recebida. Os arquivos ficam em Download/PT2VHF SDR; no Android 9, na pasta do app. A gravação IQ continua quando a faixa recebida muda, não tem o limite de 4 GB do WAV e guarda o horário e a frequência central de cada trecho; pode ser em 8 bits, como no RTL-SDR, ou 16. Qualquer gravação termina ao sair do app.
- **Arquivo WAV IQ**, no seletor de fonte, reproduz uma gravação do app, do app para PC ou de outro programa, com waterfall, zoom, frequência, modo e decodificadores livres dentro da faixa gravada. A linha do tempo mostra o horário original, pausa e salta para qualquer ponto; **Repetir** recomeça no fim. Aceita PCM de 8 e 16 bits e float de 32, de 8 kS/s a 10 MS/s. O centro vem do nome do arquivo, como `145415000Hz`, ou é perguntado.
- **Ruído**, **Notch** e **Equalizador** tratam o que se ouve e o que se grava em áudio. Os decodificadores recebem o som original.
- **Decodificar** mostra pacotes APRS de 1200 baud, dígitos DTMF e o subtom CTCSS, em NFM ou pelo microfone, mesmo com o squelch fechado.
- **CSV do CHIRP**, em Memórias, importa canais sem repetir os que já existem e exporta os salvos. Deslocamento e subtom de repetidora não são guardados.

## Recepção SSTV

Toque em **SSTV RX**: o painel abre já na escuta da fonte selecionada e liga a recepção, se preciso. **Áudio SDR** volta a decodificar o áudio demodulado da fonte selecionada no receptor. A decodificação recebe o PCM antes do volume e do squelch. **Microfone** captura o áudio do ambiente ou de uma entrada de áudio reconhecida pelo Android. **Abrir WAV** aceita áudio PCM de 16 bits, mono ou estéreo, de 8 a 96 kHz. A imagem aparece progressivamente e pode ser exportada com **Salvar PNG**.

Os modos implementados são Robot 36, Robot 72, Martin M1, Martin M2, Scottie S1, Scottie S2 e PD120. Com a fonte Microfone ligada, o SSTV usa a mesma captura do espectro. O receptor usa o cabeçalho VIS e verifica a paridade antes de começar o quadro. [Temporização dos modos SSTV](https://www.classicsstv.com/downloads/daytonpaper.pdf)

## Build

Abra a pasta no Android Studio ou execute `gradlew.bat assembleDebug` no Windows. Use JDK 17 ou 21, Android SDK 36 e Build Tools 35.0.0. O APK é gerado em `app/build/outputs/apk/debug/app-debug.apk`. Versão mínima Android 9.

## Verificação no PC

Com JDK 17 ou 21 e o compilador Kotlin 2.1 na linha de comando, execute na raiz do projeto:

```powershell
$radio = 'app/src/main/java/io/github/alexpmr/sdrandroid'
kotlinc "$radio/RadioModels.kt" "$radio/Bands.kt" "$radio/IqSources.kt" "$radio/RadioDsp.kt" "$radio/SpectrumNavigation.kt" "$radio/Waterfall.kt" "$radio/BandScan.kt" verification/ReceiverVerification.kt -jvm-target 17 -include-runtime -d receiver-verification.jar
java -jar receiver-verification.jar
```

A suíte gera amostras IQ e usa um servidor `rtl_tcp` de teste em loopback. Ela cobre demodulação, FFT, seletividade, continuidade, desempenho, erros de transporte, navegação no espectro, waterfall, scanner, squelch automático e auto sintonia.

Para a rodada estendida, execute `java -jar receiver-verification.jar --extended`. Ela inclui canais próximos às bordas da captura, rejeição de alias, IQ saturado, bloco TCP incompleto, reconexões e 120 segundos de processamento IQ com trocas de modo.

Para verificar SSTV separadamente, compile `verification/SstvVerification.kt` junto com `RadioModels.kt`, `RadioDsp.kt`, `SstvDecoder.kt` e `SstvWav.kt`, e execute o ponto de entrada `io.github.alexpmr.sdrandroid.SstvVerificationKt`. A suíte gera sinais para os sete modos e verifica cabeçalho, imagem parcial, leitura de WAV e decodificação a partir de IQ demodulado em NFM.

Para a fonte USB, compile `verification/UsbDriverVerification.kt` junto com `RadioModels.kt`, `IqSources.kt`, `RadioDsp.kt` e `UsbDriver.kt`, e execute `io.github.alexpmr.sdrandroid.UsbDriverVerificationKt`. Um driver simulado confere o pedido `iqsrc://`, a liberação do dongle, a remoção durante a captura e as mensagens de falha.

Para a análise de áudio, compile `verification/AudioVerification.kt` junto com `RadioModels.kt`, `RadioDsp.kt`, `SpectrumNavigation.kt` e `AudioAnalysis.kt`, e execute `io.github.alexpmr.sdrandroid.AudioVerificationKt`.

Para gravação, WAV IQ, CSV, decodificadores e tratamento do áudio, compile `verification/ToolsVerification.kt` junto com `RadioModels.kt`, `Bands.kt`, `IqSources.kt`, `RadioDsp.kt`, `SstvWav.kt`, `AudioFx.kt`, `Tones.kt`, `Aprs.kt`, `MemoryCsv.kt`, `IqSession.kt` e `WavFiles.kt`, e execute `io.github.alexpmr.sdrandroid.ToolsVerificationKt`.

Com o Android SDK instalado, `gradlew :verification:test` executa todas as suítes.

O teste instrumentado `ReceiverGestureVerification` usa eventos Android de dois dedos para testar a pinça e eventos de arraste para testar a navegação lateral. Em um emulador limpo, instale os APKs de depuração e execute `scripts/test_emulator.sh`. O cenário `usb` instala um driver de teste no lugar do SDR driver e percorre a recepção pelo intent `iqsrc://`. O cenário `mic` confere o microfone como fonte inicial e percorre a permissão, o espectro de áudio e o SSTV. O GitHub Actions repete esses testes a cada pull request.

## Google Play

O AAB, a ficha da loja e o passo a passo do envio estão em [docs/GOOGLE_PLAY.md](docs/GOOGLE_PLAY.md). A [política de privacidade](docs/privacidade.md) também abre pelo app.

O repositório [alexpmr/sdr-android](https://github.com/alexpmr/sdr-android) reúne código, documentação, testes e histórico. As atualizações do projeto são registradas em commits Git.
