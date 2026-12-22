# Testes da 0.6.0-alpha: análise de áudio pelo microfone

## Suíte na JVM (`AudioVerification`)

- Tons de 50 Hz a 19 kHz, em 48 e 44,1 kHz, com erro de até 3 Hz.
- Pico e nível RMS corretos em 0, -20 e -40 dBFS.
- Eixo de 0 a 24.000 Hz e unidades em Hz e MHz.
- Três tons separados do ruído e nenhum falso sinal em ruído branco.
- Quadros idênticos com blocos de 1 a 4.801 amostras.
- Aviso de microfone bloqueado, áudio saturado, entrada em Hz e desempenho.
- Escolha da fonte inicial com e sem SDR, com e sem `rtl_tcp` e com escolha salva.

## Emuladores Android 9 (API 28) e 15 (API 35)

O cenário `mic` confere o nome SDR, o microfone como fonte inicial, a permissão negada e concedida, a captura pelo `AudioRecord`, o espectro de tons gerados no teste, o marcador, o scanner, o SSTV na mesma captura, o aviso de silêncio, a troca para o simulador e o servidor `rtl_tcp` preservado ao reabrir. Os cenários `receiver` e `usb` continuam cobrindo o receptor.

## Pendente em aparelho físico

- Nível e ruído do microfone real, que variam entre celulares.
- SSTV recebido pelo ar com a fonte Microfone ligada.
- Dongle RTL-SDR por OTG.
