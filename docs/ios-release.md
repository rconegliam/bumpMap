# Preparação do BumpMap para a App Store

O repositório contém o app Android. A ficha abaixo é um rascunho para a
primeira versão nativa de iPhone, a confirmar no build que for submetido.

| Campo | Valor proposto |
| --- | --- |
| Nome | BumpMap |
| Bundle ID | `com.rconegliam.bumpmap` |
| SKU | `BumpMap-iOS` |
| Dispositivo inicial | iPhone |
| Idioma principal | Português (Brasil) |
| Idioma adicional | Inglês (Estados Unidos) |
| Categoria | Navegação |
| Disponibilidade inicial | Brasil |
| Política de privacidade | https://bumpmap.coneglis.com/privacidade |
| URL de suporte | https://bumpmap.coneglis.com/suporte |
| Contato de suporte | rconegliam@gmail.com |

## Português (Brasil)

**Subtítulo**

Mapa da qualidade das vias

**Descrição**

Confira a qualidade dos trechos medidos pela comunidade. Veja no mapa a posição aproximada de buracos e lombadas. Pesquise um município para explorar os dados disponíveis na região.

Para contribuir, comece a gravar antes de sair e mantenha o iPhone fixo durante a viagem. O BumpMap combina GPS e sensores de movimento para estimar a qualidade das vias. Os envios omitem pelo menos os primeiros e últimos 200 metros medidos de cada viagem.

A cobertura depende das contribuições dos motoristas. As condições das vias podem mudar.

**Palavras-chave**

buracos,lombadas,ruas,estradas,gps,rodovias,pavimento,trânsito,asfalto

## English (United States)

**Subtitle**

Community road quality map

**Description**

Explore road quality measured by the BumpMap community. Find approximate pothole and speed bump locations on the map. Search by municipality to see the data available in your area.

To contribute, begin recording before you drive and secure your iPhone for the trip. BumpMap uses GPS and motion sensors to estimate road quality. Uploads omit at least the first and last 200 measured meters of each drive.

Coverage depends on driver contributions. Road conditions can change.

**Keywords**

potholes,speed bumps,roads,streets,driving,road conditions,pavement,gps

## Implementação para a primeira versão

1. Criar um app SwiftUI com localização em Core Location e movimento em Core Motion. Começar pela autorização de localização durante o uso e pelo modo de localização em segundo plano durante uma sessão iniciada pelo motorista. Testar o indicador de localização e as leituras de ambos os sensores com tela bloqueada antes de fechar o desenho de gravação. Avaliar permissões adicionais somente se a implementação exigir.
2. Portar o detector, o cálculo de distância e o recorte de privacidade com os mesmos casos de teste do Android. Liberar só segmentos inteiros que estejam pelo menos 200 m depois do começo e 200 m antes do último ponto medido. Associar cada obstáculo a um segmento liberado. Descartar a cauda ainda privada ao encerrar, perder a localização ou recuperar uma sessão interrompida. Testar viagens curtas e lacunas de GPS.
3. Implementar uma fila persistente para blocos de cinco minutos e usar a [API de contribuições documentada no backend](../backend/README.md#recording-archives). Persistir UUID de instalação e credencial antes do primeiro cadastro. Gerar a credencial com 32 bytes aleatórios, representados por 64 dígitos hexadecimais minúsculos, e guardá-la no Keychain. O cadastro usa `POST /v1/installations` com Bearer e corpo `{"id":"<uuid-v4>"}`. Limitar cada requisição a 100 observações e preservar os mesmos IDs nas tentativas. Para `recording_id`, reproduzir o UUID v3 do Android derivado de `<installation-id>/bumpmap_summary_trimmed_<trip-id>` em UTF-8, sem namespace acrescentado. Remover o bloco local só após confirmar o lote completo. Testar parada, perda de sinal, retomada e reenvio no PostGIS de homologação.
4. Usar os [tiles e a busca pública](brazil-rollout.md) para renderizar o mapa compartilhado e consultar municípios sem login. Validar a atribuição do mapa, a interface em pt-BR e en-US e o fluxo de suporte. Atualizar a política pública para incluir o comportamento real do iPhone antes de enviar a ficha.

## App Store Connect e TestFlight

- Registrar o Bundle ID e criar o app na equipe Apple Developer do titular. Configurar assinatura de distribuição e perfis no Xcode. Usar o SDK mínimo exigido pela App Store Connect na data do envio.
- Gerar arquivo com **Product → Archive**, validar no Organizer e enviar inicialmente ao TestFlight. Verificar gravação com tela bloqueada, GPS aproximado ou negado, rede indisponível, encerramento e sincronização em um iPhone real.
- Incluir ícone de 1024 × 1024 px no catálogo de assets. Capturar entre uma e dez imagens da interface real em cada idioma, seguindo a tabela da Apple para a classe de tela do iPhone. Adicionar capturas de iPad se o projeto também suportar iPad.
- Preencher a classificação indicativa e as declarações de privacidade com base no binário, nos SDKs e na infraestrutura. Tratar como candidatos **Precise Location** e **Device ID**, para funcionalidade, vinculados à instalação quando retidos dessa forma. Inventariar versões dos SDKs, acesso a APIs que exigem justificativa e manifests exigidos. Responder sobre tracking conforme o que o build efetivamente faz.
- Fornecer contato de revisão e explicar como abrir o mapa sem conta, iniciar a gravação em primeiro plano e parar. Incluir no material de revisão uma demonstração da gravação enquanto a tela fica bloqueada. Responder às perguntas sobre criptografia no App Store Connect com base no binário.

[Requisitos de SDK](https://developer.apple.com/news/upcoming-requirements/) ·
[Especificações de screenshots](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/) ·
[Privacidade](https://developer.apple.com/app-store/app-privacy-details/) ·
[Privacy manifest](https://developer.apple.com/documentation/bundleresources/privacy-manifest-files) ·
[Localização em segundo plano](https://developer.apple.com/documentation/corelocation/handling-location-updates-in-the-background)
