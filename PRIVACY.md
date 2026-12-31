# Privacy

[English](#english) · [Español](#español)

## English

*Last change: December 27, 2026 (version 3.8.24).*

OpenManager has **no ads, no analytics, no accounts and no server of its own**. Nobody receives your files, the list of your apps or how you use the app.

### When it uses the internet

Only for this:

| What | Where it connects | How to avoid it |
| --- | --- | --- |
| Checking for updates, and downloading them | GitHub | Turn off the automatic check in Settings |
| Plugin and theme store | GitHub, or the repositories you add | Do not open the store |
| Installing a plugin with a program, Linux or the terminal's packages | The site of that program (GitHub, Alpine Linux, kernel.org, the distribution's mirrors) | Do not install it |
| Online translation | The service you choose: Google, MyMemory, LibreTranslate, DeepL, Microsoft or one compatible with OpenAI. **It receives the text you translate** | Do not use the translator |
| The MCP server plugin, while you have it on | It connects to nothing: the assistant you add connects to your phone. **What it reads and sees goes to that assistant and to its company** | It is off by default. Give each assistant only the permissions it needs |
| Servers and clouds you add (SFTP, SMB, FTP, WebDAV, SSH, Google Drive and others) | Those servers | Do not add them |
| What you run or open: terminal commands, scripts, web pages | Where they say | It is up to you |

As with any connection, the other side sees your IP address. Each of those services has its own privacy policy. The programs you install with a plugin are made by others and connect on their own.

A server that you add without encryption (FTP, or WebDAV with `http://`) receives your password and your files without encryption: use it only in a network you trust.

### What stays on your phone

- **Settings, bookmarks and history of the app**, in its private storage.
- **Passwords and keys.** Those of SSH connections and the translator's key are encrypted with a key of Android's keystore. Those of network storages are in the app's private storage, which other apps cannot read without root.
- **Error reports.** If the app crashes, it writes a text file in `OM2/logs`. It is not sent to anyone: you decide whether to share it. Look at it first, since it can contain names of files.
- **App activity** (root). While you watch an app, the files, addresses and services it uses are written to the app's private storage. The list is deleted when you leave that screen, unless you save it, and it is not sent to anyone.
- **MCP server** (plugin). Of each assistant's key only its SHA-256 is kept. The list of what each one has done is in the app's private storage, and you can clear it on its screen.
- **Backups and the recycle bin**, in the folders you see in Settings.

If Android's own backup is on in your phone, Android may include the app's settings in it, in your Google account. You can turn it off in Android's settings.

### Permissions

| Permission | Why |
| --- | --- |
| All files | It is a file manager |
| See the installed apps, install and uninstall | App manager and APK installer |
| Usage access (optional) | Size and last use of each app |
| Notifications and work in the background | Copies, downloads, servers, terminal and audio playback |
| Network | What the table above says |
| Nearby devices or, until Android 12, location (optional) | Only asked for by the button that creates a hotspot in Browser access, because Android requires it. The app does not read your location |
| Start with the phone | To put back what you left on, such as protections or servers |
| Change protected settings (optional) | Only if you grant it with ADB, for the editor of Android's settings database |
| Root and Shizuku (optional) | Only if you grant them, for what needs them |

### Deleting your data

Uninstalling the app, or clearing its data in Android's settings, deletes everything in its private storage. The `OM2` folder is yours and stays: delete it by hand if you do not want it.

### Changes and contact

Changes to this page are in [its history](https://github.com/uamo11/OpenManager/commits/main/PRIVACY.md). Questions: [an issue on GitHub](https://github.com/uamo11/OpenManager/issues) or [Telegram](https://t.me/yOpenManager).

## Español

*Último cambio: 27 de diciembre de 2026 (versión 3.8.24).*

OpenManager **no tiene anuncios, ni analíticas, ni cuentas, ni servidor propio**. Nadie recibe tus archivos, la lista de tus apps ni cómo usas la app.

### Cuándo usa internet

Solo para esto:

| Qué | A dónde se conecta | Cómo evitarlo |
| --- | --- | --- |
| Buscar actualizaciones y descargarlas | GitHub | Desactiva la búsqueda automática en Ajustes |
| Tienda de plugins y temas | GitHub, o los repositorios que añadas | No abras la tienda |
| Instalar un plugin con programa, Linux o los paquetes de la terminal | El sitio de ese programa (GitHub, Alpine Linux, kernel.org, los servidores de la distribución) | No lo instales |
| Traducción en línea | El servicio que elijas: Google, MyMemory, LibreTranslate, DeepL, Microsoft o uno compatible con OpenAI. **Recibe el texto que traduces** | No uses el traductor |
| El plugin MCP server, mientras lo tienes encendido | No se conecta a nada: el asistente que añades se conecta a tu teléfono. **Lo que lee y ve llega a ese asistente y a su empresa** | Está apagado por defecto. Da a cada asistente solo los permisos que necesite |
| Servidores y nubes que añadas (SFTP, SMB, FTP, WebDAV, SSH, Google Drive y otros) | Esos servidores | No los añadas |
| Lo que ejecutes o abras: comandos de la terminal, scripts, páginas web | Donde ellos digan | Depende de ti |

Como en cualquier conexión, el otro lado ve tu dirección IP. Cada uno de esos servicios tiene su propia política de privacidad. Los programas que instalas con un plugin los hacen otros y se conectan por su cuenta.

Un servidor que añadas sin cifrado (FTP, o WebDAV con `http://`) recibe tu contraseña y tus archivos sin cifrar: úsalo solo en una red de confianza.

### Qué se queda en tu teléfono

- **Ajustes, marcadores e historial de la app**, en su almacenamiento privado.
- **Contraseñas y claves.** Las de las conexiones SSH y la clave del traductor se cifran con una clave del almacén de claves de Android. Las de los almacenamientos de red están en el almacenamiento privado de la app, que otras apps no pueden leer sin root.
- **Informes de error.** Si la app se cierra por un fallo, escribe un archivo de texto en `OM2/logs`. No se envía a nadie: tú decides si lo compartes. Míralo antes, porque puede contener nombres de archivos.
- **Actividad de la app** (root). Mientras vigilas una app, los archivos, direcciones y servicios que usa se escriben en el almacenamiento privado de OpenManager. La lista se borra al salir de esa pantalla, salvo que la guardes, y no se envía a nadie.
- **MCP server** (plugin). De la clave de cada asistente solo se guarda su SHA-256. La lista de lo que ha hecho cada uno está en el almacenamiento privado de la app, y puedes borrarla en su pantalla.
- **Copias de seguridad y papelera**, en las carpetas que ves en Ajustes.

Si la copia de seguridad de Android está activada en tu teléfono, Android puede incluir en ella los ajustes de la app, en tu cuenta de Google. Puedes desactivarla en los ajustes de Android.

### Permisos

| Permiso | Para qué |
| --- | --- |
| Todos los archivos | Es un gestor de archivos |
| Ver las apps instaladas, instalar y desinstalar | Gestor de apps e instalador de APK |
| Acceso de uso (opcional) | Tamaño y último uso de cada app |
| Notificaciones y trabajo en segundo plano | Copias, descargas, servidores, terminal y audio |
| Red | Lo que dice la tabla de arriba |
| Dispositivos cercanos o, hasta Android 12, ubicación (opcional) | Solo los pide el botón que crea un punto de acceso en Acceso desde el navegador, porque Android lo exige. La app no lee tu ubicación |
| Iniciarse con el teléfono | Volver a poner lo que dejaste activado, como protecciones o servidores |
| Cambiar ajustes protegidos (opcional) | Solo si lo concedes con ADB, para el editor de la base de datos de ajustes de Android |
| Root y Shizuku (opcionales) | Solo si los concedes, para lo que los necesita |

### Borrar tus datos

Desinstalar la app, o borrar sus datos en los ajustes de Android, elimina todo lo que hay en su almacenamiento privado. La carpeta `OM2` es tuya y se queda: bórrala a mano si no la quieres.

### Cambios y contacto

Los cambios de esta página están en [su historial](https://github.com/uamo11/OpenManager/commits/main/PRIVACY.md). Preguntas: [un issue en GitHub](https://github.com/uamo11/OpenManager/issues) o [Telegram](https://t.me/yOpenManager).
