# TrollCrash 3.0.1

Plugin Paper para simular una pantalla de error y desconectar al jugador. No provoca un crash real del cliente ni daña el equipo.

## Comandos
- `/crash <jugador>`: una simulación.
- `/crash <jugador> veces <1-100> tiempo <500ms|2s|1m>`: repite la simulación cuando el jugador vuelve a entrar; el intervalo empieza al reconectarse.
- `/crash update`: consulta la última GitHub Release y descarga el JAR a `plugins/update/TrollCrash.jar`. Reinicia Paper para instalarlo.

## Permisos
- `trollcrash.use` (OP por defecto)
- `trollcrash.update` (OP por defecto)

## Compilar
Requiere Java 21 y Maven:
```bash
mvn package
```
El JAR queda en `target/TrollCrash-3.0.jar`.

## Publicar una actualización
Sube el JAR `TrollCrash-3.0.jar` como asset de una GitHub Release en este repositorio y usa una etiqueta semver, por ejemplo `v3.0.1`. El comando `/crash update` busca la última Release publicada.
