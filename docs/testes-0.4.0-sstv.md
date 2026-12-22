# Testes da recepção SSTV

**Versão** · `0.4.0-alpha`, código de versão 6.

O APK foi compilado com `assembleDebug assembleDebugAndroidTest lintDebug`, e a assinatura de depuração foi verificada. A suíte `verification/SstvVerification.kt` gera sinais a partir de temporizações publicadas e os processa no mesmo decodificador que o app usa.

| Cenário | Resultado em bancada JVM |
| --- | --- |
| Robot 36 e Robot 72 | Quadros completos de 320 × 240. |
| Martin M1 e M2, Scottie S1 e S2 | Quadros completos de 320 × 256. |
| PD120 | Quadro completo de 640 × 496. |
| Cabeçalho VIS inválido | Paridade incorreta rejeitada. |
| Transmissão interrompida | Imagem parcial preservada. |
| WAV PCM16 estéreo a 44,1 kHz | Robot 36 reconstruído após leitura do arquivo. |
| IQ sintético demodulado em NFM | Robot 36 reconstruído a partir de IQ a 240 kS/s. |

[Imagem Robot 36 reconstruída a partir de IQ de teste](imagens/sstv-robot36-decodificado.png) · [Referência de temporização](https://www.classicsstv.com/downloads/daytonpaper.pdf)

O teste instrumentado instalou o APK, mas a automação do emulador não chegou aos controles do painel SSTV. A execução completa no Android, a recepção acústica num celular físico e a recepção em RF com o RTL-SDR Blog V4 permanecem pendentes.
