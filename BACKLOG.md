# Backlog do PT2VHF SDR Tool para Android

Os itens daqui só são implementados quando for pedida uma versão nova.

## Aberto

### Mais recursos do app para PC (pedido em 22/12/2026)

> mais features, seleção de banda, modo, frequência, mais próximo do app para pc

A seleção de banda, modo, filtro, passo, VFO e memórias saiu na 0.7.0-alpha. Ainda faltam, em relação ao [app para PC](https://github.com/alexpmr/PT2VHF-SDR-Tool):

- [ ] Gravação de áudio e de IQ, e abertura de WAV IQ.
- [ ] Varredura de memórias.
- [ ] Importar e exportar memórias em CSV do CHIRP.
- [ ] Redução de ruído, notch e equalizador.
- [ ] Decodificadores de APRS, DTMF e CTCSS.

## Resolvido

### 0.8.0-alpha (pedido em 24/12/2026)

> O scanner não funcionou. o zoom/deslize no waterfall com os dedos não funcionou sempre. Não achei ajuste do brilho/cores do waterfall como na versão pc. Implemente o ajuste de automático no contraste do waterfall. Adicione auto squelch. Adicione banda automática para 433 MHz e 915. Nas bandas de HF, ajuste o modo automaticamente (usb/lsb). Adicione nas memórias uma categoria para FRS já com os canais programados.

- [x] Scanner que varre a banda, para nos sinais e lista os encontrados.
- [x] Pinça e arraste que respondem sempre, inclusive em zoom 1×.
- [x] Paletas, brilho, contraste e ajuste automático do waterfall.
- [x] Squelch automático.
- [x] Bandas de 433 MHz e 915 MHz.
- [x] USB e LSB automáticos em HF.
- [x] Categoria FRS nas memórias.

### 0.7.0-alpha

- [x] Seletor de banda, com frequência, modo e passo iniciais de cada uma.
- [x] Modos DSB e RAW e escolha da largura do filtro.
- [x] Escolha do passo de sintonia.
- [x] VFO A/B e memórias.
