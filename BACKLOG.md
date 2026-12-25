# Backlog do PT2VHF SDR Tool para Android

Os itens daqui só são implementados quando for pedida uma versão nova. Todo recurso novo entra também no backlog do [app para PC](https://github.com/alexpmr/PT2VHF-SDR-Tool/blob/main/BACKLOG.md), e vice-versa.

## Aberto

### Gravar um período inteiro e reproduzir como se fosse ao vivo (pedido em 25/12/2026)

> backlog versão pc, uma forma de se gravar um período para dar replay depois, mas não só o áudio, tudo e poder dar zoom, mudar frequencia, etc.. como se fosse ao vivo

Pedido para o PC e registrado aqui pela regra de paridade. O app já grava o IQ da faixa recebida e reabre o WAV em repetição, com waterfall, zoom, frequência e modo livres dentro da faixa gravada. Falta:

- [ ] Linha do tempo na reprodução, com horário original, pausa e salto para qualquer ponto.
- [ ] Gravações longas: hoje o arquivo termina em 4,2 GB, cerca de 18 min a 960 kS/s. Dividir em partes reproduzidas como uma só e avaliar 8 bits por componente.
- [ ] Continuar a gravação quando a faixa recebida muda, guardando cada mudança de centro. Hoje a gravação termina.
- [ ] Estimativa de tamanho e de tempo restante no armazenamento do aparelho.
- [ ] Mesmo formato de sessão do PC, para gravar em um app e abrir no outro.

## Resolvido

### 0.11.0-alpha (pedido em 25/12/2026)

> modo, adicionar Auto, que como no app pc, detecta o modo ideal a detectar.

- [x] Modo AUTO, que detecta o modo do sinal e ajusta filtro e sintonia.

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
