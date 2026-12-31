/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import java.util.Locale

/** What the person reads, in the languages of the app: English, Spanish, Chinese, Russian, Portuguese, Indonesian and Vietnamese. */
internal enum class Texts(private vararg val texts: String) {
    ABOUT("Lets an AI assistant that you choose (Claude Code, OpenCode…) work with this phone through OpenManager. Add it below, choose what it can do, and turn it on.", "Permite que un asistente de IA que tú elijas (Claude Code, OpenCode…) trabaje con este teléfono a través de OpenManager. Añádelo abajo, elige qué puede hacer y enciéndelo.", "让你选择的 AI 助手（Claude Code、OpenCode……）通过 OpenManager 操作此手机。在下方添加它，选择它能做什么，然后开启。", "Позволяет выбранному вами ИИ-ассистенту (Claude Code, OpenCode…) работать с этим телефоном через OpenManager. Добавьте его ниже, выберите, что ему можно, и включите.", "Permite que um assistente de IA que você escolher (Claude Code, OpenCode…) trabalhe com este telefone pelo OpenManager. Adicione-o abaixo, escolha o que ele pode fazer e ligue.", "Memungkinkan asisten AI pilihan Anda (Claude Code, OpenCode…) bekerja dengan ponsel ini lewat OpenManager. Tambahkan di bawah, pilih apa yang boleh dilakukan, lalu nyalakan.", "Cho phép trợ lý AI bạn chọn (Claude Code, OpenCode…) làm việc với điện thoại này qua OpenManager. Thêm nó bên dưới, chọn những gì được phép, rồi bật."),
    ON("On", "Encendido", "已开启", "Включено", "Ligado", "Menyala", "Đang bật"),
    OFF("Off", "Apagado", "已关闭", "Выключено", "Desligado", "Mati", "Đang tắt"),
    STARTING("Starting…", "Iniciando…", "正在启动…", "Запуск…", "Iniciando…", "Memulai…", "Đang khởi động…"),
    ON_USB("Only this phone, and a computer connected by USB", "Solo este teléfono y un ordenador conectado por USB", "仅限本机以及通过 USB 连接的电脑", "Только этот телефон и компьютер, подключённый по USB", "Só este telefone e um computador conectado por USB", "Hanya ponsel ini dan komputer yang terhubung lewat USB", "Chỉ điện thoại này và máy tính nối qua USB"),
    ON_NETWORK("Also from your network, always with a key", "También desde tu red, siempre con una clave", "也可从你的网络访问，始终需要密钥", "Также из вашей сети, всегда с ключом", "Também pela sua rede, sempre com uma chave", "Juga dari jaringan Anda, selalu dengan kunci", "Cả từ mạng của bạn, luôn cần khóa"),
    TURN_ON("Turn on", "Encender", "开启", "Включить", "Ligar", "Nyalakan", "Bật"),
    TURN_OFF("Turn off", "Apagar", "关闭", "Выключить", "Desligar", "Matikan", "Tắt"),
    USE_NETWORK("Allow Wi-Fi", "Permitir Wi-Fi", "允许 Wi-Fi", "Разрешить Wi-Fi", "Permitir Wi-Fi", "Izinkan Wi-Fi", "Cho phép Wi-Fi"),
    WHERE("Where it can be used from", "Desde dónde se puede usar", "可以从哪里使用", "Откуда можно подключаться", "De onde pode ser usado", "Dari mana bisa digunakan", "Có thể dùng từ đâu"),
    USB_TITLE("This phone and USB", "Este teléfono y USB", "本机和 USB", "Этот телефон и USB", "Este telefone e USB", "Ponsel ini dan USB", "Điện thoại này và USB"),
    WIFI_TITLE("Also my Wi-Fi", "También mi Wi-Fi", "还包括我的 Wi-Fi", "Также моя сеть Wi-Fi", "Também o meu Wi-Fi", "Juga Wi-Fi saya", "Cả Wi-Fi của tôi"),
    NETWORK_WARNING("Any device of your network will be able to reach it, but nothing works without a key. The connection is not encrypted: do it only in your own network, not in a public one.", "Cualquier dispositivo de tu red podrá llegar a él, aunque sin una clave no funciona nada. La conexión no va cifrada: hazlo solo en tu propia red, no en una pública.", "你网络中的任何设备都能访问它，但没有密钥什么也做不了。连接未加密：只在自己的网络中使用，不要在公共网络中使用。", "Любое устройство вашей сети сможет к нему обратиться, но без ключа ничего не работает. Соединение не шифруется: только в своей сети, не в общественной.", "Qualquer dispositivo da sua rede poderá alcançá-lo, mas sem uma chave nada funciona. A conexão não é criptografada: use só na sua própria rede, não em uma pública.", "Perangkat apa pun di jaringan Anda dapat menjangkaunya, tetapi tanpa kunci tidak ada yang berfungsi. Koneksi tidak dienkripsi: hanya di jaringan Anda sendiri, bukan jaringan publik.", "Mọi thiết bị trong mạng của bạn có thể truy cập, nhưng không có khóa thì không làm được gì. Kết nối không được mã hóa: chỉ dùng trong mạng của bạn, không dùng mạng công cộng."),
    PORT_BUSY("Another app is using the port %s", "Otra app está usando el puerto %s", "其他应用正在使用端口 %s", "Порт %s занят другим приложением", "Outro app está usando a porta %s", "Aplikasi lain sedang memakai port %s", "Ứng dụng khác đang dùng cổng %s"),
    LISTENING("AI assistants can connect: %s", "Los asistentes de IA pueden conectarse: %s", "AI 助手可以连接：%s", "ИИ-ассистенты могут подключаться: %s", "Assistentes de IA podem se conectar: %s", "Asisten AI dapat terhubung: %s", "Trợ lý AI có thể kết nối: %s"),
    PROGRAMS("Who can connect", "Quién puede conectarse", "谁可以连接", "Кто может подключаться", "Quem pode se conectar", "Siapa yang dapat terhubung", "Ai có thể kết nối"),
    NO_PROGRAMS("Nobody yet. Each assistant has a key of its own and its own permissions.", "Nadie todavía. Cada asistente tiene su propia clave y sus propios permisos.", "还没有。每个助手都有自己的密钥和权限。", "Пока никто. У каждого ассистента свой ключ и свои разрешения.", "Ninguém ainda. Cada assistente tem sua própria chave e suas permissões.", "Belum ada. Setiap asisten punya kunci dan izinnya sendiri.", "Chưa có ai. Mỗi trợ lý có khóa và quyền riêng."),
    ADD("Add an assistant", "Añadir un asistente", "添加助手", "Добавить ассистента", "Adicionar um assistente", "Tambah asisten", "Thêm trợ lý"),
    PERMISSIONS("Permissions", "Permisos", "权限", "Разрешения", "Permissões", "Izin", "Quyền"),
    REMOVE("Remove", "Quitar", "移除", "Удалить", "Remover", "Hapus", "Gỡ bỏ"),
    REMOVE_ASK("Its key stops working at once.", "Su clave deja de funcionar al momento.", "它的密钥会立即失效。", "Его ключ сразу перестанет работать.", "A chave dele para de funcionar na hora.", "Kuncinya langsung tidak berlaku.", "Khóa của nó sẽ ngừng hoạt động ngay."),
    NAME("Name", "Nombre", "名称", "Имя", "Nome", "Nama", "Tên"),
    CAN("What it can do", "Qué puede hacer", "它能做什么", "Что ему можно", "O que pode fazer", "Yang boleh dilakukan", "Được phép làm gì"),
    SAFETY("Safety", "Seguridad", "安全", "Безопасность", "Segurança", "Keamanan", "An toàn"),
    STRICT("Strict read-only", "Solo lectura estricto", "严格只读", "Строго только чтение", "Somente leitura estrito", "Hanya baca ketat", "Chỉ đọc nghiêm ngặt"),
    STRICT_D("It sees everything, also the memory of the apps if it has root, and changes nothing. Without terminal, and nobody connects by Wi-Fi.", "Lo ve todo, también la memoria de las apps si tiene root, y no cambia nada. Sin terminal, y nadie se conecta por Wi-Fi.", "可查看一切（有 root 时包括应用内存），但不能更改任何内容。不含终端，且任何人都不能通过 Wi-Fi 连接。", "Видит всё, включая память приложений при наличии root, и ничего не меняет. Без терминала, и никто не подключается по Wi-Fi.", "Vê tudo, também a memória dos apps se tiver root, e não muda nada. Sem terminal, e ninguém se conecta por Wi-Fi.", "Melihat semuanya, juga memori aplikasi jika punya root, dan tidak mengubah apa pun. Tanpa terminal, dan tidak ada yang terhubung lewat Wi-Fi.", "Xem được mọi thứ, cả bộ nhớ ứng dụng nếu có root, và không thay đổi gì. Không có terminal, và không ai kết nối qua Wi-Fi."),
    STRICT_CHOSEN("Strict read-only is chosen. Press OK to save it.", "Solo lectura estricto elegido. Pulsa Aceptar para guardarlo.", "已选择严格只读。按“确定”保存。", "Выбрано «Строго только чтение». Нажмите ОК, чтобы сохранить.", "Somente leitura estrito escolhido. Toque em OK para salvar.", "Hanya baca ketat dipilih. Tekan OK untuk menyimpan.", "Đã chọn chỉ đọc nghiêm ngặt. Nhấn OK để lưu."),
    STRICT_SAVED("Saved: %s only sees. Wi-Fi access is off.", "Guardado: %s solo puede ver. El acceso por Wi-Fi está apagado.", "已保存：%s 仅可查看。Wi-Fi 访问已关闭。", "Сохранено: %s может только смотреть. Доступ по Wi-Fi выключен.", "Salvo: %s só pode ver. O acesso por Wi-Fi está desligado.", "Tersimpan: %s hanya dapat melihat. Akses Wi-Fi mati.", "Đã lưu: %s chỉ có thể xem. Truy cập qua Wi-Fi đã tắt."),
    ROOT("It can use root and Shizuku", "Puede usar root y Shizuku", "可以使用 root 和 Shizuku", "Может использовать root и Shizuku", "Pode usar root e Shizuku", "Boleh memakai root dan Shizuku", "Được dùng root và Shizuku"),
    ROOT_D("Only if this phone has one of them. With it, it reaches what Android protects.", "Solo si este teléfono tiene alguno. Con él llega a lo que Android protege.", "仅当此手机具备其中之一时有效。启用后可访问受 Android 保护的内容。", "Только если они есть на телефоне. С ними доступно то, что защищает Android.", "Só se este telefone tiver um deles. Com ele, alcança o que o Android protege.", "Hanya jika ponsel ini memilikinya. Dengannya, bagian yang dilindungi Android dapat dijangkau.", "Chỉ khi điện thoại này có. Nhờ đó truy cập được những gì Android bảo vệ."),
    ASKS("Ask me before deleting, installing or running commands", "Preguntarme antes de borrar, instalar o ejecutar comandos", "删除、安装或运行命令前先询问我", "Спрашивать меня перед удалением, установкой или запуском команд", "Perguntar antes de apagar, instalar ou executar comandos", "Tanya saya sebelum menghapus, memasang, atau menjalankan perintah", "Hỏi tôi trước khi xóa, cài đặt hoặc chạy lệnh"),
    ASKS_D("Recommended. Without it nothing is asked, and what is deleted does not come back.", "Recomendado. Sin esto no se pregunta nada, y lo que se borre no se recupera.", "建议开启。关闭后不再询问，删除的内容无法恢复。", "Рекомендуется. Иначе вопросов не будет, а удалённое не вернуть.", "Recomendado. Sem isso nada é perguntado, e o que for apagado não volta.", "Disarankan. Tanpa ini tidak ada pertanyaan, dan yang dihapus tidak dapat kembali.", "Nên bật. Nếu tắt sẽ không hỏi gì, và những gì đã xóa không khôi phục được."),
    WITH_ROOT("With root and Shizuku", "Con root y Shizuku", "使用 root 和 Shizuku", "С root и Shizuku", "Com root e Shizuku", "Dengan root dan Shizuku", "Với root và Shizuku"),
    WITHOUT_ASKING("Does not ask before deleting", "No pregunta antes de borrar", "删除前不询问", "Не спрашивает перед удалением", "Não pergunta antes de apagar", "Tidak bertanya sebelum menghapus", "Không hỏi trước khi xóa"),
    NOTHING("It can do nothing", "No puede hacer nada", "没有任何权限", "Ничего не может", "Não pode fazer nada", "Tidak dapat melakukan apa pun", "Không được làm gì"),
    NONE("No", "No", "否", "Нет", "Não", "Tidak", "Không"),
    READ("Only see", "Solo ver", "仅查看", "Только просмотр", "Só ver", "Hanya melihat", "Chỉ xem"),
    CHANGE("See and change", "Ver y cambiar", "查看和更改", "Просмотр и изменение", "Ver e mudar", "Melihat dan mengubah", "Xem và thay đổi"),
    ALLOW("Allow", "Permitir", "允许", "Разрешить", "Permitir", "Izinkan", "Cho phép"),
    FILES("Files", "Archivos", "文件", "Файлы", "Arquivos", "Berkas", "Tệp"),
    FILES_D("Of the phone and inside archives", "Del teléfono y dentro de comprimidos", "手机中和压缩包内的文件", "На телефоне и внутри архивов", "Do telefone e dentro de compactados", "Di ponsel dan di dalam arsip", "Trên điện thoại và trong tệp nén"),
    APPS("Apps", "Apps", "应用", "Приложения", "Apps", "Aplikasi", "Ứng dụng"),
    APPS_D("Their details, installing, permissions and backups", "Sus detalles, instalar, permisos y copias", "详情、安装、权限和备份", "Сведения, установка, разрешения и копии", "Detalhes, instalar, permissões e backups", "Detail, pemasangan, izin, dan cadangan", "Chi tiết, cài đặt, quyền và bản sao lưu"),
    CODE("Code of APKs", "Código de los APK", "APK 代码", "Код APK", "Código dos APKs", "Kode APK", "Mã của APK"),
    CODE_D("Smali, Java, native code, resources, building and signing", "Smali, Java, código nativo, recursos, construir y firmar", "Smali、Java、原生代码、资源、构建和签名", "Smali, Java, нативный код, ресурсы, сборка и подпись", "Smali, Java, código nativo, recursos, montar e assinar", "Smali, Java, kode native, sumber daya, membuat, dan menandatangani", "Smali, Java, mã native, tài nguyên, đóng gói và ký"),
    DATA("Bytes and databases", "Bytes y bases de datos", "字节和数据库", "Байты и базы данных", "Bytes e bancos de dados", "Byte dan basis data", "Byte và cơ sở dữ liệu"),
    DATA_D("Hexadecimal, native libraries and SQLite", "Hexadecimal, librerías nativas y SQLite", "十六进制、原生库和 SQLite", "Hex, нативные библиотеки и SQLite", "Hexadecimal, bibliotecas nativas e SQLite", "Heksadesimal, pustaka native, dan SQLite", "Hex, thư viện native và SQLite"),
    TERMINAL("Terminal", "Terminal", "终端", "Терминал", "Terminal", "Terminal", "Terminal"),
    TERMINAL_D("Any command: with it, it can do all that OpenManager can", "Cualquier comando: con ella puede hacer todo lo que puede OpenManager", "任何命令：有了它就能做 OpenManager 能做的一切", "Любые команды: с ним можно всё, что может OpenManager", "Qualquer comando: com ele pode fazer tudo o que o OpenManager pode", "Perintah apa pun: bisa melakukan semua yang bisa dilakukan OpenManager", "Mọi lệnh: làm được mọi thứ OpenManager làm được"),
    SYSTEM("System", "Sistema", "系统", "Система", "Sistema", "Sistem", "Hệ thống"),
    SYSTEM_D("Processes, settings, log and screen captures", "Procesos, ajustes, registro y capturas de pantalla", "进程、设置、日志和屏幕截图", "Процессы, настройки, журнал и снимки экрана", "Processos, configurações, registro e capturas de tela", "Proses, setelan, log, dan tangkapan layar", "Tiến trình, cài đặt, nhật ký và ảnh màn hình"),
    NETWORK("Network", "Red", "网络", "Сеть", "Rede", "Jaringan", "Mạng"),
    NETWORK_D("Your saved servers (SFTP, FTP, SMB, WebDAV), without their passwords. With root, also what every app is connected to", "Tus servidores guardados (SFTP, FTP, SMB, WebDAV), sin sus contraseñas. Con root, también a qué está conectada cada app", "你保存的服务器（SFTP、FTP、SMB、WebDAV），不含密码。有 root 时还包括每个应用的连接", "Ваши сохранённые серверы (SFTP, FTP, SMB, WebDAV) без паролей. С root — также к чему подключено каждое приложение", "Seus servidores salvos (SFTP, FTP, SMB, WebDAV), sem as senhas. Com root, também a que cada app está conectado", "Server tersimpan Anda (SFTP, FTP, SMB, WebDAV), tanpa kata sandinya. Dengan root, juga ke mana setiap aplikasi terhubung", "Máy chủ đã lưu của bạn (SFTP, FTP, SMB, WebDAV), không kèm mật khẩu. Có root thì cả nơi từng ứng dụng đang kết nối"),
    KERNEL("Activity of the apps", "Actividad de las apps", "应用活动", "Активность приложений", "Atividade dos apps", "Aktivitas aplikasi", "Hoạt động của ứng dụng"),
    KERNEL_D("What an app does, seen from the kernel (needs root)", "Lo que hace una app, visto desde el kernel (necesita root)", "从内核查看应用的行为（需要 root）", "Что делает приложение, взгляд из ядра (нужен root)", "O que um app faz, visto do kernel (precisa de root)", "Yang dilakukan aplikasi, dilihat dari kernel (perlu root)", "Ứng dụng làm gì, nhìn từ kernel (cần root)"),
    MEMORY("Memory of the apps", "Memoria de las apps", "应用内存", "Память приложений", "Memória dos apps", "Memori aplikasi", "Bộ nhớ của ứng dụng"),
    MEMORY_D("What an app has in memory, also what you type in it. It cannot change it (needs root)", "Lo que una app tiene en memoria, también lo que escribes en ella. No puede cambiarlo (necesita root)", "应用内存中的内容，包括你在其中输入的内容。无法更改（需要 root）", "Что приложение держит в памяти, включая введённое вами. Изменить нельзя (нужен root)", "O que um app tem na memória, inclusive o que você digita nele. Não pode mudar (precisa de root)", "Isi memori aplikasi, termasuk yang Anda ketik di dalamnya. Tidak dapat mengubahnya (perlu root)", "Những gì ứng dụng có trong bộ nhớ, cả những gì bạn nhập vào. Không thể thay đổi (cần root)"),
    CONNECT("Connect it", "Conéctalo", "连接", "Подключение", "Conecte-o", "Hubungkan", "Kết nối"),
    KEY_ONCE("Copy it now: the key is not kept in the phone and is not shown again. Whoever has it can do what you have allowed.", "Cópialo ahora: la clave no se guarda en el teléfono y no se vuelve a mostrar. Quien la tenga puede hacer lo que has permitido.", "请立即复制：密钥不会保存在手机上，也不会再次显示。拥有它的人可以做你允许的事情。", "Скопируйте сейчас: ключ не хранится в телефоне и больше не будет показан. Тот, у кого он есть, может всё, что вы разрешили.", "Copie agora: a chave não fica guardada no telefone e não é mostrada de novo. Quem a tiver pode fazer o que você permitiu.", "Salin sekarang: kunci tidak disimpan di ponsel dan tidak ditampilkan lagi. Siapa pun yang memilikinya dapat melakukan yang Anda izinkan.", "Sao chép ngay: khóa không được lưu trên điện thoại và không hiện lại. Ai có khóa đều làm được những gì bạn cho phép."),
    USB_HOW("From a computer by USB, run this first:\n%s", "Desde un ordenador por USB, ejecuta antes:\n%s", "通过 USB 从电脑连接时，请先运行：\n%s", "С компьютера по USB сначала выполните:\n%s", "De um computador por USB, execute antes:\n%s", "Dari komputer lewat USB, jalankan ini dulu:\n%s", "Từ máy tính qua USB, hãy chạy lệnh này trước:\n%s"),
    COPY_FOR("Copy for %s", "Copiar para %s", "复制（%s）", "Копировать для %s", "Copiar para %s", "Salin untuk %s", "Sao chép cho %s"),
    ONLY_KEY("another program (only the key)", "otro programa (solo la clave)", "其他程序，仅密钥", "другой программы (только ключ)", "outro programa (só a chave)", "program lain (hanya kunci)", "chương trình khác (chỉ khóa)"),
    COPIED("Copied", "Copiado", "已复制", "Скопировано", "Copiado", "Disalin", "Đã sao chép"),
    NOTHING_DONE("Nothing yet", "Nada todavía", "暂无", "Пока ничего", "Nada ainda", "Belum ada", "Chưa có gì"),
    DONE("What they have done", "Lo que han hecho", "它们做过的事", "Что они сделали", "O que fizeram", "Yang telah mereka lakukan", "Những gì chúng đã làm"),
    FAILED("failed", "falló", "失败", "ошибка", "falhou", "gagal", "thất bại"),
    REFUSED("not allowed", "no permitido", "未允许", "не разрешено", "não permitido", "tidak diizinkan", "không cho phép"),
    REFRESH("Refresh", "Recargar", "刷新", "Обновить список", "Recarregar", "Segarkan", "Làm mới"),
    CLEAR("Clear", "Borrar", "清除", "Очистить", "Limpar", "Bersihkan", "Xóa"),
    WANTS("%1\$s wants to: %2\$s", "%1\$s quiere: %2\$s", "%1\$s 想要：%2\$s", "%1\$s хочет: %2\$s", "%1\$s quer: %2\$s", "%1\$s ingin: %2\$s", "%1\$s muốn: %2\$s"),
    ALLOW_15("Allow 15 min", "Permitir 15 min", "允许 15 分钟", "На 15 мин", "Permitir 15 min", "Izinkan 15 mnt", "Cho phép 15 phút"),
    A_FILE_DELETE("delete", "borrar", "删除", "удалить", "apagar", "menghapus", "xóa"),
    A_SHELL_RUN("run a command", "ejecutar un comando", "运行命令", "выполнить команду", "executar um comando", "menjalankan perintah", "chạy lệnh"),
    A_APP_REMOVE("uninstall or clear an app", "desinstalar o limpiar una app", "卸载或清除应用", "удалить или очистить приложение", "desinstalar ou limpar um app", "mencopot atau membersihkan aplikasi", "gỡ hoặc xóa dữ liệu ứng dụng"),
    A_APP_INSTALL("install an app", "instalar una app", "安装应用", "установить приложение", "instalar um app", "memasang aplikasi", "cài đặt ứng dụng"),
    A_APP_RESTORE("restore a backup of an app", "restaurar la copia de una app", "恢复应用备份", "восстановить копию приложения", "restaurar o backup de um app", "memulihkan cadangan aplikasi", "khôi phục bản sao lưu ứng dụng"),
    A_PROCESS_KILL("end a process", "cerrar un proceso", "结束进程", "завершить процесс", "encerrar um processo", "mengakhiri proses", "kết thúc tiến trình"),
    A_SETTING_WRITE("change an Android setting", "cambiar un ajuste de Android", "更改 Android 设置", "изменить настройку Android", "mudar uma configuração do Android", "mengubah setelan Android", "thay đổi cài đặt Android");

    fun get(vararg values: Any): String {
        val language = Locale.getDefault().language
        // Android still calls Indonesian by its old code.
        val index = LANGUAGES.indexOf(if (language == "id") "in" else language).coerceAtLeast(0)
        return if (values.isEmpty()) texts[index] else String.format(Locale.ROOT, texts[index], *values)
    }

    internal val count: Int get() = texts.size

    internal fun isIn(language: String): String = texts[LANGUAGES.indexOf(language)]

    companion object {
        internal val LANGUAGES = listOf("en", "es", "zh", "ru", "pt", "in", "vi")

        fun of(access: McpAccess): Texts = valueOf(access.name)
        fun of(group: McpGroup): Texts = valueOf(group.name)
        fun detailOf(group: McpGroup): Texts = valueOf(group.name + "_D")
        fun actionOf(tool: String): Texts? = entries.firstOrNull { it.name == "A_" + tool.uppercase(Locale.ROOT) }
    }
}
