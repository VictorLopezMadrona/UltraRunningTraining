# Ultra Training

App de Android para correr por intervalos: marca cada tramo con pitidos, voz y vibración, también con la pantalla apagada.

## Instalar

Descarga `UltraTraining.apk` de la [última versión](../../releases/latest) y ábrelo en el móvil. Antes de la primera salida, usa «Plan y ajustes > Probar avisos» con la pantalla bloqueada.

## GPS

La app registra el recorrido, la distancia y el ritmo de cada sesión, con gráficas en continuo, por tramo y por minuto. Da permiso de ubicación precisa «mientras se usa la app» la primera vez. Sin permiso o sin señal, el temporizador funciona igual.

Las salidas se guardan solo en el móvil, sin copia en la nube: se pierden al desinstalar la app. El mapa de fondo es opcional y se descarga de OpenStreetMap.

## Cambiar el plan

La app lee [`plan/plan.csv`](plan/plan.csv) cada vez que se abre.

| Columna | Qué es | Ejemplo |
|---|---|---|
| fecha | `AAAA-MM-DD` o `DD/MM/AAAA` | 2027-01-05 |
| repeticiones | Veces que se repite el bloque | 8 |
| correr | `minutos:segundos` | 1:00 |
| andar | `minutos:segundos`, o `0:00` | 2:00 |

Las filas con la misma fecha se hacen seguidas. El calentamiento y la calma final los añade la app.

Para usar otro plan, abre un CSV propio o pega el enlace a una tabla desde «Plan y ajustes».

## Generar el APK

Cada cambio del código en `main` lanza las pruebas y publica un APK (`.github/workflows/apk.yml`). Necesita el secreto `KEYSTORE_BASE64`, con el almacén de firma PKCS12 en base64. Sin él compila, pero no publica. Si se pierde la firma, hay que desinstalar la app para instalar versiones nuevas.
