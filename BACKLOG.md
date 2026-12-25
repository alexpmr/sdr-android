# Backlog do PT2VHF SDR Tool para Android

Os itens daqui só são implementados quando for pedida uma versão nova. Todo recurso novo entra também no backlog do [app para PC](https://github.com/alexpmr/PT2VHF-SDR-Tool/blob/main/BACKLOG.md), e vice-versa.

## Aberto

### Modo Auto (pedido em 25/12/2026)

> modo, adicionar Auto, que como no app pc, detecta o modo ideal a detectar.

- [ ] Opção "Auto" no seletor de modo, que analisa o sinal sintonizado e aplica o modo ideal.
  - Referência no PC: `detect_mode` em `pt2vhf/dsp/assist.py` e `choose_mode`/`_auto_result` em `pt2vhf/ui/main_window.py`. A detecção reconhece WFM, NFM, AM, USB, LSB e CW, ajusta também a largura do filtro e a sintonia, e não muda nada quando a confiança é menor que 55%.
  - Como no PC, analisar a cada nova sintonia, mostrar qual modo foi detectado (por exemplo, `AUTO·NFM`) e desligar o Auto quando um modo for escolhido à mão.
  - Definir a convivência com o USB/LSB automático em HF, que já existe desde a 0.8.0 e só segue a frequência.

## Resolvido

### 0.10.0-alpha (pedidos em 22 e 25/12/2026)

> em todas as versões, adicione a data da versão entre parênteses, fonte menor, do dia em que foi gerada esta versão.

- [x] Data em que a versão foi gerada, entre parênteses e em fonte menor, na tela de abertura. Vale para todas as próximas versões.

> mais features, seleção de banda, modo, frequência, mais próximo do app para pc

- [x] Gravação de áudio e de IQ, e abertura de WAV IQ.
- [x] Importar e exportar memórias em CSV do CHIRP.
- [x] Redução de ruído, notch e equalizador.
- [x] Decodificadores de APRS, DTMF e CTCSS.

### 0.9.0-alpha (pedido em 24/12/2026)

> melhorou bastante. Ainda não consegui fazer funcionar o scanner , nem em um range de frequencia nem em um grupo de memórias, por exemplo, escanear todos os frs

- [x] Varredura de uma faixa digitada.
- [x] Varredura das memórias salvas e dos 22 canais FRS.
- [x] Scanner que não fica preso em portadoras fixas nem lê IQ atrasado.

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
