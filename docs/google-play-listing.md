# Ficha do BumpMap no Google Play

| Campo | Valor |
| --- | --- |
| Nome | BumpMap |
| ID do pacote | `com.rconegliam.bumpmap` |
| Versão candidata | 0.3.0 (23) |
| Idiomas | Português (Brasil) e inglês (Estados Unidos) |
| Categoria sugerida | Mapas e navegação |
| País inicial | Brasil |
| E-mail de suporte | rconegliam@gmail.com |
| Site | https://bumpmap.coneglis.com |
| Política de privacidade | https://bumpmap.coneglis.com/privacidade |
| Suporte e pedidos de exclusão | https://bumpmap.coneglis.com/suporte |

## Português (Brasil)

**Descrição curta**

Veja a qualidade das vias, buracos e lombadas no mapa colaborativo.

**Descrição completa**

Veja como estão as ruas e rodovias medidas pela comunidade do BumpMap. As cores mostram a qualidade de cada trecho. Use os filtros para encontrar buracos e lombadas e consulte o relatório do município para ver os indicadores das vias medidas.

Para contribuir, inicie uma gravação com o carro parado e deixe o celular firme durante a viagem. O BumpMap combina GPS e sensores de movimento para estimar a qualidade da via e detectar obstáculos. A gravação pode continuar com a tela apagada.

Sem conexão, os envios ficam no celular até a próxima sincronização. O resumo enviado exclui pelo menos os primeiros e últimos 200 metros medidos de cada viagem. O mapa pode ser consultado sem criar uma conta.

A cobertura cresce com as contribuições. Os pontos de buracos e lombadas são aproximados e as condições das vias podem mudar.

**Notas da versão 0.3.0**

Visão nacional do mapa, busca de municípios no relatório e aviso de privacidade antes da primeira gravação.

## English (United States)

**Short description**

Explore road quality, potholes and speed bumps on a community map.

**Full description**

See road conditions measured by the BumpMap community. Colored segments show road quality. Filter for potholes and speed bumps or open the municipal report for a summary of measured roads.

To contribute, start recording while parked and secure your phone for the drive. BumpMap combines GPS and motion sensors to estimate road quality and detect obstacles. Recording can continue with the screen off.

When you are offline, pending uploads stay on your phone until the next sync. Uploaded summaries omit at least the first and last 200 measured meters of each drive. You can browse the map without an account.

Coverage grows as people contribute. Pothole and speed bump locations are approximate, and road conditions can change.

**Version 0.3.0 release notes**

Nationwide map overview, municipality search in the report, and a privacy notice before the first recording.

## App content

- **App access.** The public map, reports and recording start without a login. In reviewer notes, mention that location permission and device movement are needed to create observations. Confirm the review environment can reach the API and display the map without recording a drive.
- **Ads.** The Android app has no ads. Browser pages reached from the app may show separate website advertising. Confirm against the actual release.
- **Content rating and target audience.** Submit the IARC questionnaire in Play Console. Answer based on the shipping app, including the automatically aggregated public contributions. The declared audience and final rating must be set in the console.
- **Foreground service → Location.** Use this rationale in the declaration: “Drivers start and stop a road measurement session from the map. GPS is used during the active session, including while the screen is off. A persistent notification displays the active recording and a Stop action.” Record a review video showing the in-app disclosure, permission, starting a drive, the notification and Stop, and continued capture after locking and unlocking the phone.
- **Testing track.** Verify eligibility in Play Console. Personal developer accounts created after November 13, 2023 generally need 12 opted-in closed testers for 14 continuous days before applying for production access.

## Data safety draft

Use the build and the live service together when completing the form. Include
SDKs, infrastructure and any providers that receive data from the app.

| Data | Behavior to declare or verify |
| --- | --- |
| Precise location | Collected optionally for road measurement. The app sends trimmed GPS-derived coordinates and approximate obstacle positions to the server. Purpose is app functionality. Review whether public distribution of derived positions meets Google's sharing exception. |
| Device or other IDs | The app sends a random installation ID with the enrollment request. It is used to manage contributions and support requests, without a personal account. Google counts app-installation identifiers in this category. |
| Road observations | The device sends road roughness, speed and obstacle information derived from sensors. Raw accelerometer samples stay on-device. Match the transmitted summaries to the form's current data types. |
| Map requests | The app loads the OpenFreeMap basemap and queries BumpMap for measurements. Verify provider handling of IP addresses and tile requests, including position-related tile coordinates when the user centers the map. |
| Encryption and deletion | Production contribution uploads use HTTPS. Verify encryption across every in-scope app flow. Users can request deletion of contributions through the support URL. No sign-in or user account is created. |

Check the [main store listing guide](https://support.google.com/googleplay/android-developer/answer/9859152),
[asset requirements](https://support.google.com/googleplay/android-developer/answer/9866151),
[Data safety rules](https://support.google.com/googleplay/android-developer/answer/10787469),
[foreground service declaration](https://support.google.com/googleplay/android-developer/answer/13392821),
and [testing requirements for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465).
