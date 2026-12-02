# Roxou Mobilidade: o que o app lê (e o que não lê)

Versão de 29/11/2026. Vale para o APK do Fernando, o de testador e o de venda.

## Resumo em uma frase

O Roxou lê **só as ofertas de corrida da Uber Driver e da 99 Motorista**, no próprio celular, para mostrar se a corrida compensa. Ele não lê nenhum outro app e nunca toca na tela por você.

## 1. Serviço de acessibilidade ("Roxou Mobilidade – leitura de ofertas")

| Item | Como está configurado | O que significa |
|---|---|---|
| Apps que ele enxerga | `packageNames = com.ubercab.driver, com.app99.driver` | O próprio Android só entrega ao Roxou eventos desses dois apps. Banco, WhatsApp, navegador, teclado e senhas ficam de fora. |
| Gestos | `canPerformGestures = false` | Não clica, não arrasta, não aceita nem recusa corrida. |
| Teclado | `canRequestFilterKeyEvents = false` | Não vê o que você digita. |
| Conteúdo da janela | `canRetrieveWindowContent = true` | Lê os textos e os IDs da tela da Uber/99 (valor, km, tempo, bairros). |
| Print | `canTakeScreenshot = true` | Usado só quando o cartão da oferta não tem texto (a 99 e alguns cartões da Uber). |
| Ferramenta de acessibilidade | `isAccessibilityTool = false` | O app declara com honestidade que não é para pessoas com deficiência. |

### O que é lido de uma oferta
- Valor da corrida, km e tempo até o passageiro, km e tempo da viagem.
- Nota do passageiro, bairro ou endereço de embarque e de destino (quando aparecem).
- Se a oferta é da Uber ou da 99.
- Se você tocou em "Aceitar" e se a corrida começou ou terminou (para o histórico e a meta).

### Como o print funciona
1. Aparece um cartão de oferta na Uber ou na 99.
2. Se não há texto disponível, o Roxou pede ao Android um print **que fica só na memória**.
3. O texto é lido **no próprio celular** (ML Kit, sem internet), ignorando a área da janela do Roxou.
4. A imagem é **apagada na hora**. Nenhuma imagem é salva em arquivo ou enviada.
5. Ficam guardados só os números da oferta.

## 2. Janela flutuante
Aparece por cima da Uber/99 como janela de acessibilidade. Não usa a permissão "Sobrepor a outros apps". Some quando você sai do app de motorista.

## 3. O que fica guardado no celular
- Corridas, metas, locação, despesas e caixa (banco de dados do app).
- Histórico das ofertas lidas (`ofertas.txt`) e o registro de diagnóstico.
- Ajustes da janela e dos filtros.

Nada disso sai do celular sozinho. Só sai se você mesmo tocar em "Exportar" ou "Compartilhar".

## 4. O que usa internet
O app fala só com o servidor do Roxou (api-mobilidade.roxou.com.br), por HTTPS.
- **Login (obrigatório):** e-mail e o código que chega por e-mail.
- **Conta e licença:** ID do Android do aparelho (limite de 2 aparelhos e teste grátis uma vez) e a licença assinada. Sem internet, o app segue funcionando com a licença guardada.
- **Assinatura:** nome e CPF, só na hora de pagar (Pix ou cartão pelo Asaas).
- **Atualização:** o app pergunta ao servidor do Roxou se há versão nova e baixa o APK de lá.

As ofertas, corridas, valores e metas **não** são enviados.

## 5. Permissões do app

| Permissão | Para quê |
|---|---|
| Acessibilidade (ligada por você) | Ler as ofertas da Uber e da 99. |
| Internet | Login, licença e atualização pelo servidor do Roxou. |
| Notificações | Aviso da corrida aceita, com os botões "Embarque" e "Destino". |
| Ignorar otimização de bateria (pedida por você) | O Android não fechar o Radar no meio do turno. |
| Ver se Waze e Google Maps estão instalados | Abrir o mapa no app certo. |

O app **não** pede: localização, câmera, microfone, contatos, SMS, ligações, arquivos, "Sobrepor a outros apps" nem instalação de outros apps.
