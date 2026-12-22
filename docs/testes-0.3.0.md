# PT2VHF SDR Tool — scanner, gestos e auto sintonia

**Versão testada** · `0.3.0-alpha`, código de versão 5  
**Bancada** · JVM no Windows e emulador Android 17 com o receptor e o APK de instrumentação assinados e instalados.

## Teste instrumentado no Android

| Recurso | Resultado |
| --- | --- |
| Pinça de dois dedos | Os eventos Android com dois ponteiros reduziram a janela visível de **240 kHz para 134 kHz**. O espectro e o waterfall usam a mesma janela. |
| Arraste horizontal | O centro visível foi de **145,415 MHz** para **145,468 MHz** e voltou para **145,418 MHz** no gesto oposto. O VFO continuou sintonizado em 145,430 MHz durante o arraste. |
| Restaurar zoom | O botão **Zoom** voltou à visão completa da captura. |
| Scanner | Na captura simulada, mostrou sinais em **145,4300 MHz** e **145,3043 MHz**. |
| Auto sintonia | A partir de **145,425 MHz**, encontrou o sinal próximo e ajustou o VFO para **145,430 MHz**. |
| Selecionar resultado | Um toque no outro resultado do scanner levou o VFO para **145,3043 MHz**. |

A execução Android terminou com os seis controles verificados.

Em verificações separadas, enviar o app para segundo plano encerrou a recepção. Ao voltar, o painel abriu com a sessão desligada no mesmo processo. A rotação de retrato para paisagem também preservou a frequência sintonizada de **145,415 MHz**.

## Testes no PC

**37 cenários passaram.** As verificações novas mediram o ponto de ancoragem da pinça, os limites do arraste, a manutenção do zoom ao mudar o centro de captura e a seleção de sinais na porção visível. Com apenas piso de ruído, o scanner devolveu uma lista vazia e a auto sintonia ficou sem candidato.

A rodada também processou **120 s de IQ a 960 kS/s** com cinco trocas de modo, produzindo **5.760.000 amostras PCM e 1.500 FFTs**. Foram verificadas 12 conexões sucessivas ao servidor de teste, EOF durante um bloco incompleto e cancelamento de leitura.

## Uso da alfa

- Abra o **Simulador**, toque em **Ligar** e aproxime ou afaste dois dedos sobre o gráfico para mudar o zoom.
- Com zoom, deslize para os lados para ver outro trecho da captura. Toque em **Zoom** para restaurar a faixa inteira.
- **Scanner** acompanha a janela visível. Toque num resultado para sintonizá-lo.
- **Auto sintonia** procura uma portadora perto do VFO e pode escolher o sinal mais forte da janela quando não há candidato próximo. O ajuste fino de USB e LSB é feito pelo VFO.

O teste do **RTL-SDR Blog V4 via USB OTG** permanece pendente em um celular físico. Os sinais usados nesta rodada foram gerados em software.
