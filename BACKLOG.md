# Backlog do PT2VHF SDR Tool para Android

Os itens daqui só são implementados quando for pedida uma versão nova. Todo recurso novo entra também no backlog do [app para PC](https://github.com/alexpmr/PT2VHF-SDR-Tool/blob/main/BACKLOG.md), e vice-versa.

## Aberto

### Decodificar e escutar DMR, D-STAR, P25 e C4FM (pedido em 28/12/2026)

> backlog todas as versões: Decodificar e escutar DMR, D-STAR, P25, C4FM

- **Pedido:** decodificar e escutar voz digital DMR, D-STAR, P25 e C4FM. C4FM foi lido como Yaesu System Fusion (YSF).
- **O que mostrar:** áudio e metadados quando houver: indicativo ou ID, talkgroup, slot (DMR), NAC (P25), mensagens e GPS.
- **Codecs e patentes (consultado em 28/12/2026, sem parecer jurídico):**
  - D-STAR (AMBE) e P25 Fase 1 (IMBE): patentes dadas como expiradas ([KB9MWR](https://www.qsl.net/kb9mwr/projects/dv/codec/ambe.html), [Wikipedia](https://en.wikipedia.org/wiki/Multi-Band_Excitation)).
  - DMR, P25 Fase 2 e YSF (AMBE+2): a patente [US8359197B2](https://patents.google.com/patent/US8359197B2/en), da DVSI, consta como ativa nos EUA até 20/05/2028. A situação no Brasil não foi verificada.
  - A [mbelib](https://github.com/szechyjs/mbelib) tem código em licença ISC, mas avisa que o binário pode depender de licença de patente.
- **Viabilidade:** o [DSD-neo](https://github.com/arancormonk/dsd-neo) declara os quatro modos e tem app Android próprio (arm64, Android 10 ou mais novo), sinal de que a decodificação cabe no celular. Não foi testado aqui.
- **Caminhos:** embutir código nativo (o app hoje é Kotlin puro, sem NDK) ou escrever os decodificadores em Kotlin. O DSD-neo é GPL-3.0-or-later: embuti-lo obrigaria a distribuir o app inteiro nos termos da GPL.
- **A decidir antes de implementar:**
  - [ ] Qual dos dois caminhos seguir.
  - [ ] Como tratar o AMBE+2 no Google Play. Uma opção é começar por D-STAR e P25 Fase 1 e mostrar só os metadados de DMR e YSF.
- **Fora do escopo:** decifrar comunicações criptografadas e transmitir.
- **Aceite:** com o dongle, ouvir voz inteligível e conferir os metadados em cada modo entregue, sem travar o waterfall.

## Resolvido

### 0.12.0-alpha (pedido em 25/12/2026)

> backlog versão pc, uma forma de se gravar um período para dar replay depois, mas não só o áudio, tudo e poder dar zoom, mudar frequencia, etc.. como se fosse ao vivo

- [x] Linha do tempo na reprodução, com horário original, pausa e salto para qualquer ponto.
- [x] Gravações longas em um arquivo só, sem o limite de 4 GB, em 8 ou 16 bits.
- [x] A gravação continua quando a faixa recebida muda, guardando cada mudança de centro.
- [x] Estimativa de tamanho e de quanto cabe no armazenamento.
- [x] Mesmo formato de sessão do PC.

Falta conferir com o dongle: 1 h de gravação com uma mudança de faixa no meio.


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
