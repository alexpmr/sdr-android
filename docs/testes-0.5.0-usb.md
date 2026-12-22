# Testes do RTL-SDR por USB OTG

**Versão** · `0.5.0-alpha`, código de versão 7.

Nenhum teste desta rodada usou um dongle físico. O IQ é sintético, e um driver de teste ocupa o lugar do SDR driver da Signalware.

## Na JVM

`gradlew :verification:test` executou 37 cenários do receptor, 11 do SSTV e 9 da fonte USB. Todos passaram.

| Cenário USB | Resultado |
| --- | --- |
| Pedido `iqsrc://` | Endereço, porta livre, 960 kS/s, centro e ganho automático no formato que o driver lê. |
| Falhas do driver | Cada código conhecido gera uma orientação em português. |
| Sessão completa | Sintonia em HF e VHF sem comando de amostragem direta, áudio AM recuperado e um único comando de saída. |
| Cancelar antes de abrir | O dongle é liberado mesmo sem recepção iniciada. |
| Desligar durante a leitura | Leitura liberada em cerca de 150 ms, sem prender a interface. |
| Dongle removido | A orientação é diferente da de um driver que não respondeu. |
| Comandos aceitos | O app não envia comandos fora da lista informada pelo driver. |
| Sessões sucessivas | Oito ciclos, com o dongle liberado em cada um. |
| Folga de buffers | Áudio e descarte cobrem as transferências USB de 137 ms. |

## Em emuladores de API 28 e 35

| Cenário | Resultado |
| --- | --- |
| Simulador, pinça, arraste, scanner e auto sintonia | Passou nas duas versões. |
| Pedido ao driver, retorno e recepção | Sinal AM a −10 dBFS com 960 kHz de captura. |
| Troca entre 145,430 e 14,250 MHz | Nível esperado em cada frequência. |
| Desligar e ligar de novo | O driver de teste recusa a segunda sessão se não receber o comando de saída. Ele a aceitou. |
| Sem dongle | Orientação sobre OTG e receptor desligado. |

## Bancada pendente

Registrar modelo do celular, versão do Android e versão do SDR driver em cada linha.

| Teste | V4 | V4L |
| --- | --- | --- |
| Autorização USB, nome do dongle na tela e **RECEBENDO** | | |
| FM comercial em WFM por 10 minutos, sem falhas de áudio | | |
| Repetidora ou APRS em 144 a 146 MHz, NFM | | |
| HF abaixo de 28,8 MHz, AM ou SSB, pelo upconverter do dongle | | |
| Desligar, abrir outro app de SDR e voltar | | |
| Puxar o cabo durante a recepção e religar | | |
| Aquecimento e consumo de bateria em 30 minutos | | |
