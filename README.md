# TrollCrash 3.0.3

Plugin Paper para simular una pantalla de error y desconectar al jugador. No provoca un crash real del cliente ni daña el equipo.

## Comandos
- `/crash <jugador>`: una simulación.
- `/crash <jugador> veces <1-100> tiempo <500ms|2s|1m>` o `/crash <jugador> <veces> <tiempo>`: repite la simulación cuando el jugador vuelve a entrar; el intervalo empieza al reconectarse.
- `/crash stop <jugador>`: cancela la secuencia activa de ese jugador.
- `/crash update`: consulta la última GitHub Release y descarga la nueva versión. Si hay actualización, reemplaza el jar del plugin (o lo guarda en `plugins/update/`) y, según la configuración, reinicia el servidor automáticamente para aplicarla.
- `/crash update restart`: busca actualización y reinicia el servidor si encuentra una.

## Auto-actualización
`config.yml`:
- `update.auto-check: true` — revisa al arrancar y cada cierto tiempo.
- `update.intervalo-horas: 6`
- `update.auto-aplicar: notify` — `notify` (solo avisa) o `restart` (reinicia solo al descargar).
- `update.reinicio-cuenta-atras-segundos: 120`
- `sesion-expira-minutos: 15` — una secuencia caduca si el jugador no vuelve.

## Permisos
- `trollcrash.use` (OP por defecto)
- `trollcrash.update` (OP por defecto)

## Compilar
Requiere Java 21 y Maven:
```bash
mvn package
```
El JAR queda en `target/TrollCrash-3.0.3.jar`.

## Publicar una actualización
Sube el JAR como asset de una GitHub Release con etiqueta semver (por ejemplo `v3.0.3`). El comando `/crash update` busca la última Release publicada.
