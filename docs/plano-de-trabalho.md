# Plano de trabalho — PT2VHF SDR Tool

**Projeto de destino** · [alexpmr/sdr-android](https://github.com/alexpmr/sdr-android)  
**Referência funcional** · [PT2VHF SDR Tool para desktop](https://github.com/alexpmr/PT2VHF-SDR-Tool)  
**Proposta** · Receptor SDR Android de operação local, em português do Brasil, com painel de rádio PT2VHF, sintonia por toque, espectro e waterfall.

## 1. Produto e prioridade

A primeira versão pública deve cumprir três fluxos completos. O radioamador pode abrir o simulador e ouvir um sinal de demonstração, conectar um servidor `rtl_tcp` na rede local ou ligar um RTL-SDR compatível por USB OTG. Em cada fluxo, consegue sintonizar, trocar de modo, visualizar o espectro, ouvir áudio e salvar uma memória. O fluxo USB faz parte da primeira versão pública e depende da bancada. Um APK alfa com simulador e rede pode ser validado antes.

| Prioridade | Entrega | Critério prático |
| --- | --- | --- |
| Alfa | Simulador, `rtl_tcp`, painel, espectro, waterfall, NFM, WFM mono, AM, USB, LSB e CW | Sintonizar e ouvir sinais conhecidos. Repetir a sessão com e sem rede disponível. |
| Beta de bancada | RTL-SDR por USB OTG, WAV IQ, DSB e RAW conforme semântica do desktop, memórias e gravação | Validar o dongle físico, abrir gravações de referência e exportar áudio e IQ. |
| Versão 1.0 | Fluxos da beta estabilizados, CHIRP, band presets, ajuda, acessibilidade, diagnóstico, teste de atualização | Recepção utilizável em celulares da matriz e compatibilidade publicada por combinação de aparelho, dongle e driver. |
| 1.1 | Varredura de memórias, scanner por FFT, APRS/AX.25 em recepção, CTCSS e DTMF | Cada recurso passa por testes com amostras conhecidas e sinais reais onde aplicável. |
| Versões seguintes | Gravação por atividade, tráfego, mapas, satélites, mais fontes, DSP avançado e transcrição local | Cada integração tem uma entrega e um aceite próprios. |

O código desktop serve de referência para os formatos de arquivo, casos de teste, comportamento dos controles e identidade visual. Kotlin e APIs do Android formam a aplicação móvel. A matriz de paridade deve registrar o commit de referência e distinguir entre código disponível, release distribuída e validação em RF. O changelog do desktop já registra dependências externas e pendências de bancada em RS41 e S-meter calibrado. [Changelog do desktop](https://github.com/alexpmr/PT2VHF-SDR-Tool/blob/main/CHANGELOG.md)

## 2. Experiência do receptor

- **Primeira abertura.** Oferecer “Experimentar simulador”, “Conectar servidor” e “Conectar SDR USB”. Explicar cabo OTG e driver quando essa fonte for escolhida. Carregar a última configuração salva e aguardar a ação de iniciar a recepção.
- **Receptor.** LCD com frequência, modo, VFO A/B, passo, nível recebido, banda e estado da fonte. Exibir separadamente a frequência central de captura e a frequência sintonizada quando houver deslocamento. Usar dBFS para o nível relativo. Exibir dBm e escala S calibrada somente com perfil de calibração validado. Limpar o medidor se o fluxo IQ parar.
- **Sintonia.** Toque no gráfico para sintonizar, pinça para zoom, arraste horizontal para deslocar a janela e ação para centralizar. Atalhos de banda e troca de VFO. Entrada numérica com unidade clara e aceitação de vírgula ou ponto decimal. Arredondamento ao passo configurado e feedback ao ultrapassar a faixa adquirida ou suportada pela fonte. Ajuste de largura de canal preservando o lado útil em USB e LSB.
- **Espectro e waterfall.** Traço do FFT, marcador de frequência, filtro selecionado e histórico. Zoom de exibição independente da taxa IQ. Escala automática e manual, com temas de contraste alto. Registrar descontinuidade em retunings e perdas. Qualquer alinhamento de histórico após mudança de frequência deve usar a frequência associada a cada linha.
- **Áudio.** Volume, mudo, squelch com indicador aberto/fechado, pré-ajustes de filtro e seleção de de-ênfase WFM de 50/75 µs. Comportamento definido ao receber ligação, mudar a rota de saída ou desconectar fones. Entrada de microfone dispensável ao demodular IQ.
- **Memórias.** Criar, editar, excluir e buscar por frequência, nome e categoria. Favoritos no receptor, perfis locais por região, importação com prévia e relatório de linhas rejeitadas. Preservar offset e tom nos formatos de intercâmbio quando suportados, com offset informativo para o receptor. Validar o ciclo de ida e volta com CHIRP e o desktop. [Formato CSV do CHIRP](https://chirpmyradio.com/projects/chirp/wiki/CSV_HowTo)
- **Celular e tablet.** Em retrato, frequência e controles essenciais ao alcance do polegar. Em paisagem, mais área para espectro, waterfall e painel lateral. Oferecer comandos acessíveis equivalentes aos gestos, rótulos para TalkBack e indicadores legíveis sem depender de cor. Renderização contínua com estado da interface separado da taxa de amostragem.

## 3. Fontes de sinal e hardware

| Fonte | Implementação proposta | Validação |
| --- | --- | --- |
| Simulador | Gerador IQ determinístico com sinais NFM, WFM, AM, SSB e CW, ruído e eventos temporizados. Usar o mesmo processamento das fontes reais. | Frequências e níveis conhecidos, áudio correspondente, regressões de DSP e demonstração sem rede. |
| `rtl_tcp` | Host e porta escolhidos pelo usuário, leitura do cabeçalho `RTL0`, I/Q intercalado em 8 bits sem sinal e comandos de sintonia, taxa, ganho e PPM quando suportados. Tratar fragmentação TCP, fechamento e timeout. | Servidor de teste determinístico e servidor Osmocom com dongle real. Testar falha de conexão, perda de Wi-Fi, troca de rede e cancelamento. [Implementação Osmocom](https://github.com/osmocom/rtl-sdr/blob/master/src/rtl_tcp.c) |
| RTL-SDR USB OTG | Primeira opção a validar é um driver Android instalado pelo usuário, chamado via `iqsrc://`, com transporte em loopback. Aguardar o retorno do driver antes de abrir o socket e usar a lista de comandos suportados quando fornecida. Confirmar ciclo de vida, erros reportados, liberação do dongle e compatibilidade com a versão exata do driver. | Testar permissão, ausência de driver, múltiplos drivers instalados, dongle ocupado, retirada durante captura e religamento. Cobrir RTL2832U/R820T2 ou R860 e RTL-SDR Blog V4/R828D, separando compatibilidade VHF/UHF de HF. [Driver Android](https://github.com/signalwareltd/rtl_tcp_andro-) · [Guia do Blog V4](https://www.rtl-sdr.com/v4/) |
| USB integrado | Alternativa se o driver externo não atingir a matriz. Android USB Host para permissão e acesso ao dispositivo, ponte NDK e backend compatível com descritor autorizado pelo Android. Exige revisão prévia das licenças, ABIs e manutenção. | Desempenho, desligamento limpo e testes em aparelhos ARM64 e com páginas de 16 KB para todo binário nativo distribuído. [USB Host](https://developer.android.com/develop/connectivity/usb/host) · [Páginas de 16 KB](https://developer.android.com/guide/practices/page-sizes) |
| WAV IQ | Abrir WAV estéreo PCM16 intercalado I/Q pela seleção de arquivos do Android. Ler metadados úteis e frequência central no padrão de nome do desktop. Solicitar o centro quando desconhecido e limitar a sintonia à largura gravada. | Amostras do desktop, arquivos grandes, cabeçalhos inválidos e fim de arquivo. Confirmar equivalência de áudio e posição RF. [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) |
| Expansão | SigMF e formatos IQ adicionais, fontes remotas como KiwiSDR e integrações específicas de Airspy, HackRF e SDRplay. Avaliar SoapySDR em host externo como caminho de compatibilidade. | Critérios próprios por protocolo, modelo, licença e plataforma. [Especificação SigMF](https://sigmf.org/) |

O `rtl_tcp` padrão deve ser tratado como transporte sem autenticação ou proteção de tráfego. Usar em rede confiável ou pelo endereço de uma rede privada já configurada pelo usuário. O serviço USB externo deve escutar somente em loopback. Planejar o fluxo de autorização de rede local no Android 17 quando o app mirar API 37 ou superior, inclusive mensagem de erro útil quando a permissão for negada. Permissões USB e de rede são solicitadas no momento do uso da fonte. [Código do rtl_tcp](https://github.com/osmocom/rtl-sdr/blob/master/src/rtl_tcp.c) · [Permissão de rede local](https://developer.android.com/privacy-and-security/local-network-permission)

Ganho automático/manual, PPM, amostragem direta e Bias-T aparecem conforme as capacidades confirmadas. O app só solicita ativação de Bias-T por ação explícita e deve distinguir o comando enviado do estado elétrico confirmado. Alguns dongles podem sair do driver com Bias-T forçado por configuração persistente. Para HF, testar separadamente a amostragem direta do Blog V3 e a sintonia HF do Blog V4. [Guia do RTL-SDR Blog V4](https://www.rtl-sdr.com/v4/)

## 4. Arquitetura e desempenho

1. **Interface e sessão.** Kotlin, Jetpack Compose e Canvas para LCD e waterfall. ViewModel para estado e ações. Motor de recepção independente da tela, com uma sessão ativa e estados de desconectado, conectando, recebendo, interrompido e erro. Persistir configurações e VFOs em DataStore. Usar Room para memórias e, quando necessário, registros pesquisáveis. Partir de Android 9/API 28 como mínimo proposto e confirmar a faixa de aparelhos. Verificar SDK, AGP e JDK quando fixar o Gradle Wrapper. [Compatibilidade do Android Gradle Plugin](https://developer.android.com/build/releases/about-agp)
2. **Aquisição.** Adaptadores para fontes IQ com contrato comum. Bloco com amostras, taxa, centro e marca de descontinuidade. Separar leitura e DSP, reutilizar buffers e limitar filas. Cancelar conexões e liberar áudio, arquivos e USB ao parar. Diferenciar saturação local, falta de amostras e perda de transporte nos diagnósticos.
3. **DSP.** Rotação digital para o canal selecionado, filtro antialias e decimação, filtro de canal, demodulação e reamostragem para áudio PCM a 48 kHz. WFM usa taxa intermediária compatível com a largura escolhida. Implementar e validar AGC, bloqueio de DC, squelch com histerese e retardo, de-ênfase e BFO de CW. Reservar pontos de processamento independentes para medição, gravação e decodificadores. Comparar os resultados com vetores gerados e com o desktop.
4. **Visualização.** FFT com janela, escala em dBFS e bins referenciados à frequência. Começar com tamanhos de 2.048 a 8.192 pontos, atualização visual de 15 a 25 Hz e redução adaptativa em aparelhos mais lentos. Priorizar continuidade do áudio ao reduzir o ritmo de desenho. Preservar a ordem das amostras e reportar descontinuidades ao DSP.
5. **Áudio Android.** Começar com `AudioTrack` em modo streaming, medir `underrun` e latência, ajustar buffer e respeitar foco e roteamento de áudio. Implementar escuta com tela apagada após estabilizar a sessão em primeiro plano, iniciada pelo usuário com notificação e botão de parar. Selecionar o tipo de serviço aplicável conforme reprodução e dispositivo conectado. [Foco de áudio](https://developer.android.com/media/optimize/audio-focus) · [Tipos de serviço em primeiro plano](https://developer.android.com/develop/background-work/services/fgs/service-types)
6. **Gravação.** WAV de áudio mono PCM16 a 48 kHz e IQ estéreo PCM16 na taxa de captura. Gravação com contador, espaço disponível, limite de duração/tamanho, finalização de cabeçalho e política para arquivo parcial. Dividir WAV IQ em trechos e deixar explícito o centro associado a cada trecho. Planejar parada ou segmentação ao mudar centro/taxa. Confirmar compatibilidade com o desktop por reprodução cruzada.
7. **Otimização.** Começar com DSP Kotlin/JVM medido em aparelho real. Migrar pontualmente FFT, filtros ou decimação para NDK se o perfil mostrar que o processamento consome a margem do áudio ou excede as metas térmicas. Isolar código nativo e custos de cópia/JNI. [Perfetto no Android](https://developer.android.com/tools/perfetto)

### Metas de bancada propostas

| Métrica | Meta inicial e medição |
| --- | --- |
| Vazão IQ | Qualificar 0,96 e 1,92 MS/s no lançamento. Testar 2,4 MS/s como opção conforme o aparelho. Em `rtl_tcp`, 1,92 MS/s × 2 bytes equivale a 3,84 MB/s ou 30,72 Mb/s de payload, antes da sobrecarga de rede. |
| Disco | Áudio PCM16 mono a 48 kHz usa cerca de 346 MB/h. IQ PCM16 a 1,92 MS/s usa 7,68 MB/s ou 27,65 GB/h. Medir capacidade de gravação real com margem e espaço de segurança. |
| Continuidade | Trinta minutos por sessão de referência com áudio e waterfall, sem crash, ANR, crescimento contínuo da memória ou `underruns` recorrentes. Registrar taxa de perda IQ, lacunas audíveis e picos de fila. |
| Interação | Resposta visual de sintonia local em até 100 ms no percentil 95 como meta. Medir separadamente a retomada do áudio e a estabilização após retuning físico, com objetivo de até 500 ms em LAN estável e em USB. |
| Precisão | Tom localizado no bin previsto dentro de um bin FFT, com fonte sintética. Medir filtro, taxa de áudio, seleção USB/LSB, de-ênfase, ganho, ruído e squelch com tolerâncias definidas por vetor. |
| Autonomia | Medir porcentagem de bateria por hora, temperatura e limitação térmica em tela ligada/apagada e com USB alimentado externamente. Fixar metas por aparelho após a primeira medição e comparar regressões. |

## 5. Recursos úteis após o receptor básico

| Ordem | Recurso | Dependência e aceite |
| --- | --- | --- |
| 1 | Varredura de memórias com prioridade, bloqueio, retomada após silêncio e favoritos | Reusar o estado de sintonia e o squelch. Testar filtros por categoria, dwell e parada manual. |
| 2 | Scanner por espectro com ruído adaptativo, descobertas e gravação por atividade | Separar tempo de retune e aquisição. Confirmar detecção em IQ anotado, taxa de falso alarme e início da fala com buffer de pré-gravação. |
| 3 | APRS/AX.25 AFSK 1200, DTMF e CTCSS em recepção | Usar áudio do canal antes de efeitos de escuta. Validar FCS e pacotes APRS conhecidos, tons e rejeição de falsos positivos. Adicionar histórico local, CSV e mapa opcional. [Dire Wolf como referência](https://github.com/wb2osz/direwolf) |
| 4 | ADS-B, AIS e radiossondas | Começar importando saídas JSON/NMEA como no desktop. Identificar origem e idade de cada dado. Avaliar depois decodificação embarcada, separando visualização de validação RF. RS41 exige dados de referência e recepção real confirmada. [readsb](https://github.com/wiedehopf/readsb) · [AIS-catcher](https://github.com/jvde-github/AIS-catcher) · [radiosonde_auto_rx](https://github.com/projecthorus/radiosonde_auto_rx) |
| 5 | Trilhas e satélites | Exportações GPX/KML e mapa com cache conforme o provedor. Previsões com TLE/OMM e SGP4, indicador de idade dos elementos e compensação de Doppler em recepção. [CelesTrak](https://celestrak.org/NORAD/documentation/gp-data-formats.php) · [Política de tiles OSM](https://operations.osmfoundation.org/policies/tiles/) |
| 6 | DSP e ferramentas avançadas | AGC ajustável, noise blanker, notch, equalizador, redução de ruído, WFM estéreo/RDS, histórico IQ e VFOs simultâneos na mesma faixa. Cada opção tem orçamento de CPU e memória. SSTV e outros decodificadores entram por disponibilidade de amostras e demanda. |
| 7 | RNNoise e transcrição local | RNNoise opcional na fonia e transcrição local com modelo baixado por ação do usuário. Worker com fila limitada, limite térmico e avaliação de áudio fraco e indicativos em português. Preservar o caminho original para decodificadores. [RNNoise](https://github.com/xiph/rnnoise) · [whisper.cpp](https://github.com/ggml-org/whisper.cpp) |

## 6. Riscos e como tratá-los

| Risco | Impacto | Tratamento e evidência |
| --- | --- | --- |
| USB OTG e energia variam entre celulares | Alto | Testar permissões, dongle, cabo de dados, aquecimento e hub alimentado. Publicar combinações testadas e descrever sintomas de alimentação insuficiente. |
| Driver externo incompatível, indisponível ou com ciclo de vida instável | Alto | Prova de conceito no início. Verificar versões de Android, V4, retorno do intent e reconexão. Decidir sobre backend interno com base na matriz, licenças e esforço apurado. |
| Exibição correta com áudio errado | Alto | Validar cada modo por áudio de referência e áudio RF, com atenção a espelhamento IQ, lado de SSB, erro de frequência, aliasing e nível. |
| Filas acumulam atraso, CPU estrangula ou áudio falha | Alto | Filas limitadas, medição de pressão e `underruns`, redução de taxa gráfica e perfis de amostragem. Confirmar em aparelho intermediário e em sessões longas. |
| Link Wi-Fi ruim ou permissão de rede negada | Alto | Separar diagnóstico de autorização, conexão e fluxo. Expor taxa, atraso, perdas e opção de taxa menor. Reconexão com limite e cancelamento. |
| Gravação deixa WAV inválido ou lota armazenamento | Alto | Verificar espaço e capacidade do destino, limitar segmentos, detectar escrita curta, finalizar cabeçalho e sinalizar arquivo incompleto. Testar espaço baixo e encerramento abrupto. |
| Leitura absoluta incorreta ou Bias-T inadequado | Alto | Exibir dBFS por padrão, validar calibração por equipamento e separar Bias-T ligado de ganho RF. Usar matriz de compatibilidade e instruções do fabricante. [Guia do Blog V4](https://www.rtl-sdr.com/v4/) |
| Licenças, modelos e bibliotecas nativas bloqueiam distribuição | Alto | Inventariar código reaproveitado, ativos, dependências, binários e pesos. Verificar obrigações de atribuição e redistribuição para cada release e verificar 16 KB se houver bibliotecas nativas. [Requisitos de 16 KB](https://developer.android.com/guide/practices/page-sizes) |
| Dados de recepção e mapas expõem atividade ou localização | Alto | Gravação, compartilhamento e exportação sob ação do usuário. Diagnóstico com endereços e conteúdo omitidos por padrão. Localizador manual para funções que o aceitem. Validar a documentação de privacidade com os fluxos implementados e os serviços de mapas efetivamente usados. |
| Portar todo o desktop adia o uso básico | Alto | Manter marcos independentes. Priorizar recepção, áudio, sintonia, termal e hardware. Medir cada recurso avançado em seu próprio ciclo. |
| Presets incorretos ou desatualizados | Médio | Identificar fonte e revisão, verificar frequências com o ePDFF e permitir edição. Usar os presets para sintonia de recepção. [Consulta ePDFF da Anatel](https://sistemas.anatel.gov.br/se/modulos/plano/consulta) |

## 7. Ordem de execução e saídas

| Marco | Trabalho | Evidência de saída | Esforço indicativo |
| --- | --- | --- | --- |
| M0 · Referência e bancada | Congelar commit do desktop, inventariar telas e formatos, registrar decisões, testar `rtl_tcp` e driver USB em um protótipo técnico. | Matriz de paridade, relatório com versões e decisão sobre USB. | 3–5 dias úteis |
| M1 · Alfa funcional | Estrutura Android, simulador, DSP, áudio, painel, FFT/waterfall, VFO e recepção por rede. | APK alfa, suíte de vetores e demonstração de recepção simulada e via servidor. | 2–3 semanas |
| M2 · Beta de bancada | USB OTG, WAV IQ, persistência e CHIRP, gravações, modos restantes, erros e recuperação. | APK beta, testes cruzados com desktop/CHIRP e matriz RF com evidência. | 3–5 semanas |
| M3 · Estabilização e entrega | Acessibilidade, áudio com tela apagada, sessões longas, diagnóstico de falhas, desempenho, documentação, assinatura de teste e atualização de uma versão anterior. | APK instalável, código reproduzível, relatório de validação e candidato a distribuição. | 2–3 semanas |
| M4 · Scanner e decodificação | Varredura, scanner e APRS/DTMF/CTCSS por incrementos. | Amostras de referência, resultados RF e uma versão com cada função validada. | 2–4 semanas iniciais |

Estimativa para uma pessoa desenvolvendo, com bancada e direito de acesso ao código disponíveis, de **8 a 12 semanas úteis de trabalho para o candidato 1.0**. O intervalo é para planejamento. Reavaliar após M0, especialmente se o projeto precisar integrar e manter o driver USB. A etapa de publicação tem prazo separado conforme canal e revisão.

## 8. Validação e equipamentos de bancada

- **Ambiente.** Android Studio, SDK, Gradle Wrapper, JDK compatível, ADB, emulador para interface e aparelhos reais para áudio e USB. CI para build, lint, testes Kotlin e testes instrumentados essenciais, com binários de teste identificados pelo commit.
- **Equipamento.** Um Android intermediário com OTG e outro com versão recente do sistema. Adicionar aparelho mais antigo ou de entrada compatível com o SDK mínimo. Um dongle RTL2832U/R820T2 ou R860 e um Blog V4, cabo OTG, hub alimentado se necessário, antena adequada e fones/Bluetooth para QA de áudio. Um desktop ou Raspberry Pi com `rtl_tcp` e roteador Wi-Fi para a matriz.
- **Amostras.** Sinais gerados e gravações IQ autorizadas, com centro, taxa, modo, nível e resultado esperado. Usar sinais públicos conhecidos e um gerador de referência acoplado por cabo/atenuação para medir precisão e sensibilidade em bancada. GNU Radio pode gerar e analisar sinais de teste, com comparação paralela no app desktop. [GNU Radio](https://www.gnuradio.org/)
- **Testes de sessão.** Abrir e parar repetidamente, negar permissão USB, desconectar dongle, perder rede, servir pacotes fracionados, mudar modo e VFO rapidamente, rotacionar tela, bloquear aparelho, receber chamada, alternar Bluetooth e gravar com pouco espaço. Exercitar também memórias antigas após migração.
- **Relatório.** Registrar modelo, SoC, Android, driver, dongle, firmware quando aplicável, fonte, taxa IQ, sessão, perda observada e resultado. Usar os estados “validado com amostra”, “validado em bancada RF” e “pendente”. Reproduzir a falha a partir de um log local exportável sem áudio ou IQ por padrão.

## 9. Entrega, distribuição e decisões

- **Entregáveis.** Código-fonte e instruções de build no repositório de destino, APK de teste, manual rápido com capturas do app real, amostras autorizadas, matriz de hardware, changelog e relatório de verificação. Automatizar versionamento coerente de APK/AAB e documentar atualização e migração de configuração.
- **Canais.** Começar com APK de teste. Para eventual distribuição pública, preparar o APK de release para o site PT2VHF e o AAB para testes no Google Play, com aprovação específica de publicação. Se o mesmo `applicationId` for usado por mais de um canal, decidir a estratégia de assinatura e atualizar uma instalação real entre builds antes de anunciar interoperabilidade. Validar Play App Signing, ficha, política de privacidade, segurança de dados e exigências vigentes. A política consultada indica API 36 para novos apps móveis e atualizações no prazo de 31/08/2026. Conferir novamente no envio. [Política de API do Google Play](https://support.google.com/googleplay/android-developer/answer/11926878) · [Assinatura de apps](https://developer.android.com/studio/publish/app-signing)
- **Decisões da primeira etapa.** Confirmar quais celulares e dongles estarão disponíveis para a bancada, homologar o fluxo de USB e escolher o identificador definitivo antes de assinar releases. O plano assume Android 9 como mínimo provisório, português do Brasil como idioma inicial, operação em recepção e USB OTG como parte da versão 1.0.
- **Condição de aceite da versão 1.0.** Compilação reproduzível, três fluxos principais verificados, teste físico USB, gravações e memórias interoperáveis, comportamento medido sob carga, acessibilidade dos comandos essenciais e documentação de hardware, driver e limitações efetivamente observadas.
