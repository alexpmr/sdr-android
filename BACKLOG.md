# Backlog do PT2VHF SDR Tool para Android

Os itens daqui só são implementados quando for pedida uma versão nova.

## Aberto

### Mais recursos, mais próximo do app para PC (pedido em 22/12/2026)

> mais features, seleção de banda, modo, frequência, mais próximo do app para pc

Referência: [PT2VHF SDR Tool para desktop](https://github.com/alexpmr/PT2VHF-SDR-Tool). Comparação feita no código das duas versões:

| Tema | Android 0.6.2-alpha | App para PC |
| --- | --- | --- |
| Banda | Não há seleção | Teclas de banda (`pt2vhf/ui/bandkeys.py`) |
| Modo | NFM, WFM, AM, USB, LSB, CW, com largura fixa | Também DSB e RAW, com larguras de filtro por modo (`pt2vhf/dsp/receiver.py`) |
| Frequência | Digitação, toque no espectro e botões − e + com passo fixo por modo | Passo escolhido de 10 Hz a 100 kHz (`STEPS` em `pt2vhf/ui/panels.py`) |

Proposta de escopo, a confirmar ao iniciar a versão:

- [ ] Seletor de banda, com frequência e modo iniciais de cada uma.
- [ ] Modos DSB e RAW e escolha da largura do filtro.
- [ ] Escolha do passo de sintonia.
- [ ] Painel com organização mais próxima da do app para PC.
- [ ] Levantar os demais recursos do app para PC e definir a ordem, com o [plano de trabalho](docs/plano-de-trabalho.md): memórias, gravação e decodificadores.
