# PT2VHF SDR Tool — testes adicionais da alfa

**Versão verificada** · `0.2.0-alpha`, código de versão 4  
**Ambientes** · Windows com JVM e emulador Android 17, API 37  
**Sinais** · IQ sintético e servidor `rtl_tcp` local controlado, com encaminhamento ADB no teste Android

O APK instalado no emulador teve o mesmo SHA-256 do APK da alfa. O pacote de código-fonte inclui a suíte reproduzível em `verification/ReceiverVerification.kt` e o comando de execução no README.

## Resultados no PC

**21 cenários passaram.**

| Grupo | Casos | Resultado observado |
| --- | --- | --- |
| Entrada de frequência | 1 | Aceitou vírgula e ponto, aceitou os dois limites e rejeitou valores inválidos ou fora da faixa da interface. |
| Demodulação | 6 | NFM, WFM, USB e LSB recuperaram o tom de 720 Hz. AM recuperou 1.000 Hz. CW recuperou 750 Hz. |
| Espectro e nível | 2 | FFT em 240 e 960 kS/s localizou sinais acima e abaixo da frequência central nos bins esperados. Nível medido de cerca de −12,04 dBFS para amplitude sintética de 0,25. |
| Continuidade | 2 | Cada taxa produziu 9.600 amostras de áudio idênticas ao processar o mesmo IQ em um bloco ou em blocos irregulares. |
| Seletividade | 3 | USB e LSB separaram cerca de 56 dB entre as duas faixas laterais no vetor sintético. O receptor AM preservou o tom desejado com uma portadora concorrente a 50 kHz. |
| Ausência de sinal | 1 | Com IQ zerado, o PCM ficou silencioso e a leitura atingiu −120 dBFS. |
| Processamento contínuo | 2 | Em cada taxa, 30 s de IQ produziram 1.440.000 amostras PCM e 375 FFTs. Foram 16,550 s de execução a 240 kS/s e 13,888 s a 960 kS/s nessa bancada. |
| Transporte `rtl_tcp` | 4 | Recebeu cabeçalho e IQ fragmentados, enviou comandos de taxa, ganho e sintonia e recuperou 1.000 Hz de áudio. Também detectou cabeçalho inválido e fim do fluxo, encerrou leitura ociosa após 2,504 s e liberou a leitura bloqueada ao fechar o socket. |

Os tempos de processamento referem-se ao DSP e às FFTs na JVM do PC, com o emulador aberto em paralelo. Os valores de seletividade e nível referem-se aos sinais de referência gerados pela suíte.

## Resultados no Android

| Cenário | Resultado observado |
| --- | --- |
| Abertura | Instalação confirmada pela comparação do APK. A atividade principal ganhou foco e a interface do receptor apareceu após a abertura. A duração exata do splash ficou sem medição instrumental. |
| Simulador NFM | O receptor entrou em **RECEBENDO** em 145,430 MHz e exibiu espectro, waterfall e nível de aproximadamente −10 dBFS. |
| Sintonia e squelch | A entrada `146,520` sintonizou 146,520 MHz. Com squelch ajustado a −30 dBFS e nível observado de −43 dBFS, o receptor exibiu **silenciado**. |
| Sessão `rtl_tcp` | O Android recebeu o fluxo sintético a 960 kS/s em modo AM. O painel exibiu **RECEBENDO** e aproximadamente −6 dBFS. O servidor registrou os comandos de taxa, ganho e sintonia esperados. |
| Encerramento de sessão | O botão **Desligar** encerrou a conexão e o painel voltou a **DESLIGADO**. |

[Captura do simulador no Android](imagens/pt2vhf-sdr-tool-teste-simulador.png) · [Captura da recepção rtl_tcp de teste](imagens/pt2vhf-sdr-tool-teste-rtl-tcp.png)

## Bancada física

A listagem ADB apresentou somente o emulador. A inspeção USB do Windows não encontrou um identificador correspondente a um RTL-SDR conhecido. A compatibilidade do **RTL-SDR Blog V4 em um celular físico** permanece pendente, incluindo alimentação USB OTG, driver, recepção com antena, estabilidade e saída de áudio do aparelho. A sessão Android desta rodada usou exclusivamente amostras IQ produzidas pelo servidor de teste.
