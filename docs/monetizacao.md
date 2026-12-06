# Monetização do BumpMap

**Status: estudo para o futuro. Nenhum anúncio, SDK de publicidade ou plano pago foi implementado.**

## Website: Google AdSense

- Cadastrar o site no AdSense com um domínio próprio sob nosso controle, como `bumpmap.coneglis.com`. Publicar conteúdo original e útil além do mapa (por exemplo, metodologia, cobertura e limitações). O Google analisa o site; o domínio e o conteúdo não garantem aprovação.
- Se aprovado, começar com poucos banners manuais em páginas públicas de conteúdo. Não exibir anúncios no painel municipal (`/painel`), no relatório (`/painel/relatorio`) nem em sua versão impressa ou PDF.
- Publicar uma política de privacidade que descreva publicidade, cookies e tratamento de dados. Antes de ativar anúncios, revisar as obrigações da LGPD e as regras de consentimento do Google para as regiões atendidas. Não repassar coordenadas ou trajetos do BumpMap aos anúncios.

## Android: Google AdMob

- Usar AdMob, não AdSense, para banners nativos no app. Limitar a telas destinadas ao uso com o veículo estacionado. Não carregar nem exibir anúncios durante a gravação, no mapa de condução ou em telas usadas ao dirigir.
- Atualizar a política de privacidade e a seção **Segurança dos dados** do Google Play para refletir os dados efetivamente tratados pelo app e pelo SDK. Manter a explicação destacada sobre coleta e uso de localização, inclusive em segundo plano se aplicável, separada de qualquer consentimento publicitário.
- Testar com IDs de demonstração e verificar que o SDK não solicita anúncios durante a gravação. A receita dependerá da audiência e do inventário elegível; não há valor garantido.

## Alternativa: assinatura para prefeituras

Manter o mapa público gratuito e avaliar um plano pago para equipes municipais, com opções como exportações, relatórios periódicos, gestão de usuários e suporte. Antes de implementar, conversar com prefeituras para validar quais recursos ajudariam no trabalho de vistoria e manutenção.

## Próximos passos, se houver decisão de implementar

1. Validar demanda e estimar audiência, custos e receita de cada alternativa.
2. Conferir as regras atuais do [AdSense](https://support.google.com/adsense/) e do [AdMob](https://support.google.com/admob/), e revisar privacidade e consentimento antes de adicionar qualquer código.
3. Testar um piloto pequeno, medir receita e impacto na experiência e só então decidir se vale ampliar.
