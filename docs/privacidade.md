# Política de Privacidade do PT2VHF SDR Tool para Android

Última atualização: 25 de dezembro de 2026 (versão 0.11.0-alpha)

Esta política se aplica ao aplicativo **PT2VHF SDR Tool** para Android (`com.pt2vhf.sdr`).

## Resumo

O aplicativo não coleta nem compartilha dados pessoais. Não há cadastro, anúncios, estatísticas de uso nem rastreamento. O sinal de rádio, o áudio e as imagens são processados no próprio aparelho.

## O que o aplicativo usa

- **Microfone (opcional).** É usado para mostrar o espectro do som, quando a fonte **Microfone** está selecionada e você toca em **Ligar**, para decodificar uma imagem, quando você abre **SSTV RX** com a fonte **Microfone** ou toca em **Microfone** no painel SSTV, e para decodificar APRS, DTMF e CTCSS, com o painel **Decodificar** aberto. A captura termina ao tocar em **Desligar** ou **Parar** e ao sair da tela do aplicativo. O áudio é processado na hora, no aparelho, e não é gravado, reproduzido nem enviado.
- **Internet e rede local.** Para receber sinais, o aplicativo se conecta somente ao servidor `rtl_tcp` cujo endereço você informar, ou ao driver do SDR instalado no próprio aparelho. Ele envia comandos de rádio, como frequência, taxa e ganho, e recebe amostras do sinal. O operador do servidor que você escolher vê o endereço IP da conexão e as frequências pedidas. O protocolo `rtl_tcp` não tem criptografia, por isso use servidores em rede confiável.
- **Atualizações.** Ao ser aberto, o aplicativo pergunta ao Google Play instalado no aparelho se há uma versão nova. A consulta e a instalação são feitas pelo Google Play, conforme a [política de privacidade do Google](https://policies.google.com/privacy).
- **Dongle USB.** Para usar um RTL-SDR no cabo OTG, o aplicativo pede ao **SDR driver**, um aplicativo separado da Signalware, que abra o dongle. Esse aplicativo tem a sua própria política de privacidade. O PT2VHF SDR Tool lê o nome do dongle para mostrá-lo na tela.
- **Gravações.** Quando você toca em **Gravar**, o áudio ou o sinal IQ recebido pelo rádio é salvo em Download/PT2VHF SDR, no aparelho (no Android 9, na pasta do aplicativo). O arquivo IQ guarda também o horário e a frequência recebida. Outros aplicativos com acesso aos seus arquivos podem abri-lo. O som do microfone não pode ser gravado pelo aplicativo.
- **Arquivos.** O aplicativo abre apenas o arquivo WAV ou CSV que você escolher e salva a imagem PNG ou a lista de memórias apenas no local que você indicar.
- **Pacotes APRS.** Os indicativos, posições e mensagens decodificados são mostrados na tela e não são salvos nem enviados.
- **Configurações.** As memórias que você salvar, as últimas frequências, o modo, o filtro, o volume, o squelch, a redução de ruído, o notch, o equalizador, as cores do waterfall, a opção e a faixa do scanner, a fonte escolhida e o endereço do servidor `rtl_tcp` ficam no armazenamento privado do aplicativo.

## Exclusão dos dados

As configurações são apagadas ao desinstalar o aplicativo ou ao limpar os dados dele nas configurações do Android. As imagens, as gravações e as listas que você salvou continuam onde estão, exceto as gravações do Android 9, que são apagadas com o aplicativo.

## Crianças

O aplicativo é destinado a radioamadores e radioescutas e não é direcionado a crianças.

## Contato

PT2VHF · [www.pt2vhf.com](https://www.pt2vhf.com)
