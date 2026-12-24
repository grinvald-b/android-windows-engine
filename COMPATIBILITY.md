# Compatibility

2026-12-24, version `3be41c9`: 300 apps, 300 of them tested.

Each was installed from its file, opened in a window of its own (in its box), used for 20 seconds by a program that touches what can be touched, and opened once more. The apps are those that the store shows first, and then from every category by the hash of the name, so not chosen because they work.

**"works" means only that**: it was installed, opened, used and opened again without a crash or an empty screen. It does not mean that every function of it was tried. No account was used, so what comes after a sign-in is not tested.

| | Apps | Of those tested |
|---|---:|---:|
| works | 200 | 67% |
| look at it | 86 | 29% |
| no screen of its own | 3 | 1% |
| fails the second time | 1 | 0% |
| opens, then fails | 5 | 2% |
| does not open | 5 | 2% |
| not installed | 0 | 0% |
| not tested | 0 |  |

The first picture came after 0.3 seconds in the middle, and after 1.5 in the slowest tenth (two apps at once, on a machine without a graphics card).

29 of the apps have native code for ARM64 only, which is translated: 26 of these came through all of it.

| App | Category | Version | Code | Result | Why |
|---|---|---|---|---|---|
| 5G Proxy Pro `com.tokyoxpa3.androidproxy` | VPN & Proxy | 1.9.2 | ARM64 | works |  |
| Acoustic `com.metalshard.projectwave` | Radio | 1.4 |  | works |  |
| AdAway `org.adaway` | DNS & Hosts | 6.1.4 | x86-64 | works |  |
| AdGuard Content Blocker `com.adguard.android.contentblocker` | Firewall | 2.8.0 |  | works |  |
| Aegis Authenticator `com.beemdevelopment.aegis` | Password & 2FA | 3.4.3 | x86-64 | works |  |
| Agendula: Tasks `de.jeanlucmakiola.agendula` | Task | 1.5.2 | x86-64 | works |  |
| Aiyo `com.beradeep.aiyo` | AI Chat | 1.0.9 | x86-64 | works |  |
| AnkiDroid: Flashcards `com.ichi2.anki` | Science & Education | 2.25.3 | x86-64 | works |  |
| AntennaPod - Podcast Player `de.danoeh.antennapod` | Multimedia | 3.13.0 | x86-64 | works |  |
| Anti-Vocale `com.antivocale.app` | Speech Recognizer | 1.18.2 | x86-64 | works |  |
| App Manager `io.github.muntashirakon.AppManager` | App Manager | 4.1.1 | x86-64 | works |  |
| AppListBackup `org.androidlabs.applistbackup` | App Manager | 2.0.3 | x86-64 | works |  |
| ArrMatey `com.dnfapps.arrmatey` | Download | 1.2.3 | x86-64 | works |  |
| Astro Strike `com.astrostrike.game` | Shooter Game | 1.1 | ARM64 | works |  |
| Aucards `vadimerenkov.aucards` | Text to Speech | 2.6.6 | x86-64 | works |  |
| Auxio `org.oxycblt.auxio` | Local Media Player | 4.1.5 | x86-64 | works |  |
| BatteryBot `com.darshancomputing.BatteryIndicator` | Battery | 12.0.0 |  | works |  |
| Beam `montafra.beam` | Battery | 2.6 | x86-64 | works |  |
| Bitcoin Ticker (+Widget) `dev.steamy.bitcointicker` | Market & Price | 2.7.1 |  | works |  |
| Bivouac `com.bivouac.app` | Navigation | 2.8.0 | x86-64 | works |  |
| Blazify `com.blazify.music` | Online Media Player | 9.21.0 | x86-64 | works |  |
| Bodhi Timer `org.yuttadhammo.BodhiTimer` | Meditation | 6.3.0 |  | works |  |
| Bondwidth `com.phonepvr.friends` | Contact | 1.1.6 | x86-64 | works |  |
| BoutScoring `com.razielo.boutscoring` | Sports & Health | 1.1 | x86-64 | works |  |
| Braincup - Brain Training `com.inspiredandroid.braincup` | Educational Game | 3.9.0 | x86-64 | works |  |
| Breezy Weather `org.breezyweather` | Internet | 6.2.3_freenet | x86-64 | works |  |
| CalEF (Calendar Entry Formatter) `de.k3b.android.calef` | Calendar & Agenda | 1.1.2.1 |  | works |  |
| Cashiro `com.ritesh.cashiro` | AI Chat | 2.1.61 | ARM64 | works |  |
| ChineseTtsTflite `com.benjaminwan.chinesettstflite` | Text to Speech | 0.5.0 | ARM64 | works |  |
| Chooser `com.uravgcode.chooser` | Dice | 1.5.0 | x86-64 | works |  |
| ChordReader 2 `org.hollowbamboo.chordreader2` | Lyrics | 2.4.2 |  | works |  |
| Cinnamon `com.sosauce.cinnamon` | Contact | 1.5.0 | ARM64 | works |  |
| ClaviRom `clavirom.keyboard` | Clipboard | 3.8.1 | x86-64 | works |  |
| Clio Audiobook Player `de.clio.audiobook` | Audiobook | 1.0.8 | x86-64 | works |  |
| Clock You `com.bnyro.clock` | Alarm Clock | 13.0 | x86-64 | works |  |
| Cofi - Brew Timer `com.omelan.cofi` | Timer | 1.21.5 | x86-64 | works |  |
| Complica4 `eu.veldsoft.complica4` | Puzzle Game | 1.3 |  | works |  |
| Compose Stopwatch `com.justdeax.composeStopwatch` | Stopwatch | 1.9.1 | x86-64 | works |  |
| Cool Mic `cc.echonet.coolmicapp` | Cast | 1.3.0 | x86-64 | works |  |
| CPU Stats `jp.takke.cpustats` | System | 3.0.3 | x86-64 | works |  |
| croc-app `com.dking.crocapp` | File Transfer | 6.1.0 | x86-64 | works |  |
| Currencies: Exchange Rate Calculator `de.salomax.currencies` | Market & Price | 1.23.0 |  | works |  |
| Debitum `org.ebur.debitum` | Finance Manager | 1.7.2 |  | works |  |
| DeBurrow `dev.debene.gopher` | Browser | 2.0.4 | x86-64 | works |  |
| DoNotNotify `com.donotnotify.donotnotify` | Notification | 7.4 | x86-64 | works |  |
| Dragon Launcher `org.elnix.dragonlauncher` | Launcher | 4.7.4 (Têtard) | x86-64 | works |  |
| DuckRun `de.informationsanarchistik.teapot.megamichi.duckrun` | Platformer Game | 3.1.1 | ARM64 | works |  |
| Dungeon Crawl Stone Soup `org.develz.crawl` | Role-Playing Game | 0.35.0-2-g68a83ab4c3 | x86-64 | works |  |
| Easy Dice `net.pejici.easydice` | Dice | 1.9.1 |  | works |  |
| Eat Poop You Cat `dev.develsinthedetails.eatpoopyoucat` | Party Game | 1.4.6 |  | works |  |
| Element Classic `im.vector.app` | Internet | 1.6.62 | x86-64 | works |  |
| Encrypt Text `dk.meznik.jan.encrypttext` | Text Encryption | 1.2.3 |  | works |  |
| eXch. `io.github.pitonite.exch_cx` | Market & Price | 1.4.0 | x86-64 | works |  |
| FileManagerSphere `com.etb.filemanager` | File Manager | 1.1.1 |  | works |  |
| Finder `ru.seva.finder` | Location Tracker & Sharer | 2.4 |  | works |  |
| Fire Strike Retro `com.eightsines.firestrike.opensource` | Shooter Game | 2.0 | x86-64 | works |  |
| Forkgram `org.forkgram.messenger` | Internet | 13.4.7.0 | ARM64 | works |  |
| Fossify Calendar `org.fossify.calendar` | Calendar & Agenda | 1.12.2 | x86-64 | works |  |
| Fossify Camera Beta `org.fossify.camera` | Camera | 1.5.0 | x86-64 | works |  |
| Fossify Clock Beta `org.fossify.clock` | Alarm Clock | 1.6.0 | x86-64 | works |  |
| Fossify File Manager `org.fossify.filemanager` | File Manager | 1.6.5 | x86-64 | works |  |
| Fossify Gallery `org.fossify.gallery` | Gallery | 1.14.3 | x86-64 | works |  |
| Fossify Notes Beta `org.fossify.notes` | Note | 1.7.0 | x86-64 | works |  |
| Grazer Linuxtage `at.linuxtage.Eventfahrplan` | Schedule | 1.8.29-glt-Edition | x86-64 | works |  |
| Gurgle `org.billthefarmer.gurgle` | Word Game | 1.36 |  | works |  |
| Image Compressor `io.ahxxm.ic` | Graphics | 9.0 | x86-64 | works |  |
| InkOrb `com.wian.inkorb` | Draw | v509 · 2026-10-03 |  | works |  |
| INSTEAD `org.emunix.insteadlauncher` | Visual Novel | 0.10 | x86-64 | works |  |
| Intra `app.intra` | DNS & Hosts | 1.5.1 | x86-64 | works |  |
| InviZible Pro: Tor & Firewall, DNSCrypt & I2P `pan.alexander.tordnscrypt.stable` | DNS & Hosts | 7.6.0 | ARM64 | works |  |
| Janus Glossa `com.anysoftkeyboard.janus` | Translation & Dictionary | 0.1.8 | x86-64 | works |  |
| jQuarks viewer `com.oF2pks.jquarks` | Browser | 1.0-24 |  | works |  |
| K-9 Mail `com.fsck.k9` | Email | 26.1 | x86-64 | works |  |
| KeePassDX Passkey Vault `com.kunzisoft.keepass.libre` | File Encryption & Vault | 4.6.2 | x86-64 | works |  |
| Kryptos `com.kryptos.android` | Messaging | 3.0 | ARM64 | works |  |
| Kvaesitso `de.mm20.launcher2.release` | Launcher | 1.42.1-fdroid | x86-64 | works |  |
| LeanType Keyboard `com.leanbitlab.leantype` | Clipboard | 4.4.4 | ARM64 | works |  |
| Let's Bend: Harmonica Tuner `de.schliweb.bluesharpbendingapp` | Music Practice Tool | 3.9.0 | x86-64 | works |  |
| Libre Contacts Backup `com.ashkanrafiee.librecontactsbackup` | Contact | 2.10.0 |  | works |  |
| LinxShare `com.kolktech.linxshare` | File Transfer | 1.666 | x86-64 | works |  |
| Lissen: Audiobookshelf client `org.grakovne.lissen` | Audiobook | 1.13.11-release | x86-64 | works |  |
| MA Unblock Jam `com.vayunmathur.games.unblockjam` | Board Game | v2.6.13 | ARM64 | works |  |
| mail `de.monocles.mail` | Email | 1.2.3 |  | works |  |
| maripànaTokana `orinasa.njarasoa.maripanatokana` | Weather | 2026.12.14.01 | x86-64 | works |  |
| Mastodon `org.joinmastodon.android` | Connectivity | 2.13.8 |  | works |  |
| Matrix Rain Live Wallpaper `app.matrixrain` | Wallpaper | 1.0.3 |  | works |  |
| meine Gleitzeit - my flextime `de.leverbursche.meinegleitzeitapp` | Time Tracker | 1.19 |  | works |  |
| Memento `de.mwarning.memento` | Draw | 2.1.1 |  | works |  |
| Meshenger `d.d.meshenger` | Voice & Video Chat | 4.4.8 | x86-64 | works |  |
| MGit `com.manichord.mgit` | Code & Forge | 1.7.0 | x86-64 | works |  |
| Minimal Currency Converter `com.simonimal.minimalcurconv` | Unit Convertor | 1.0 |  | works |  |
| Mitch `ua.gardenapple.itchupdater` | App Store & Updater | 2.3.3 |  | works |  |
| Mood Cairns `com.lcdcode.moodcairns` | Mental Health | 1.3.1 | x86-64 | works |  |
| MoodyRoutine `com.ndev.moodyroutine` | Digital Wellbeing | 1.0.1 | x86-64 | works |  |
| Moonlight Game Streaming `com.limelight` | Emulator | 12.2 | x86-64 | works |  |
| MorseLightCrypt `com.javimetallab.morselightcrypt` | Flashlight | 1.2.1 | x86-64 | works |  |
| MyMood `com.nima.mymood` | Mental Health | 2.1.0 | x86-64 | works |  |
| mythmote `tkj.android.homecontrol.mythmote` | Remote Controller | 1.11.0.0 |  | works |  |
| Naija Ludo + `com.mshdabiola.ludo.foss` | Board Game | 3.1.6 | x86-64 | works |  |
| NekoVideo `com.nkls.nekovideo` | Cast | 1.14.0 | ARM64 | works |  |
| News Provider `m.co.rh.id.a_news_provider` | News | 2.6.0 | x86-64 | works |  |
| Notification Vault `com.zygisk_enc.notivault` | Notification | 3.1.1 | x86-64 | works |  |
| ntfy - PUT/POST to your phone `io.heckel.ntfy` | Push | 1.25.2 | x86-64 | works |  |
| Number Guesser `com.numguesser.tonio_rpchp.numberguesser` | Party Game | 5.0.0 |  | works |  |
| NWS Weather Alerts Widget `net.justdave.nwsweatheralertswidget` | Weather | 2.3.1 | x86-64 | works |  |
| Oblivion `net.oblivion.wipe` | Emergency Action | 1.0.8 |  | works |  |
| Offline Translator `dev.davidv.translator` | OCR | 0.8.7 | ARM64 | works |  |
| OnionShare `org.onionshare.android.fdroid` | File Transfer | 0.2.3-beta | x86-64 | works |  |
| OpenBanners Overlay `org.openbanners.overlay` | Game Helper | 69 |  | works |  |
| OpenCalc `com.darkempire78.opencalculator` | Calculator | 3.2.0 |  | works |  |
| OpenCloud `eu.opencloud.android` | Cloud Storage & File Sync | 1.3.2 |  | works |  |
| OpenComicVine `org.proninyaroslav.opencomicvine` | Ebook Reader | 1.1.4 | x86-64 | works |  |
| openCook `com.food.opencook` | Recipe Manager | 0.5 | x86-64 | works |  |
| Organic Maps・Offline Map & GPS `app.organicmaps` | Navigation | 2026.12.02-5-FDroid | x86-64 | works |  |
| OTG Master `app.fayaz.otgmaster` | File Encryption & Vault | 0.5.4 | x86-64 | works |  |
| Otoscope `dev.rubec.otoscope` | Camera | 0.11.1 | x86-64 | works |  |
| Overchan (fork) `bus.chio.wishmaster` | Forum | 1.0.3 | x86-64 | works |  |
| Oversec `io.oversec.one` | Text Encryption | 1.5.15 |  | works |  |
| Pancake counter `com.git.amarradi.palatschinkencounter` | Recipe Manager | 2.4 |  | works |  |
| PasswdSafe `com.jefftharris.passwdsafe` | Password & 2FA | 6.27.2 | x86-64 | works |  |
| Payanam `io.payanam` | Habit Tracker | 1.2.0 | x86-64 | works |  |
| PB Schedule Viewer `com.metalshard.hyperion` | Schedule | 1.3 | x86-64 | works |  |
| PDF Docket `me.d3sox.pdfwallet` | Pass Wallet | 1.15.0 | x86-64 | works |  |
| Pearlnode `com.pearlnode` | Remote Controller | 1.0 | x86-64 | works |  |
| Personal Health Records `com.taotao.healthtracker` | Health Manager | 1.1.7 |  | works |  |
| Phone Golf `com.phonegolf.app` | Casual Game | 1.2.1 | x86-64 | works |  |
| Photok - Secure Photo Vault `dev.leonlatsch.photok` | Gallery | 3.11.0 | x86-64 | works |  |
| Picocrypt-NG `io.github.picocrypt_ng.picocrypt_ng` | File Encryption & Vault | 3.0 | x86-64 | works |  |
| Pile `es.pile` | File Manager | 1.2.11 |  | works |  |
| PillMate `com.d4vram.pillmate` | Medication | 2.1.0 | x86-64 | works |  |
| PipePipe `InfinityLoop1309.NewPipeEnhanced` | Internet | 5.6.2 | x86-64 | works |  |
| Pix-EzViewer `com.perol.asdpl.play.pixivez.libre` | Graphics | 2.5.0 | x86-64 | works |  |
| Pocket Paint `org.catrobat.paintroid` | Draw | 2.14.0 |  | works |  |
| Prayer Time Muter `com.prayertimemuter` | Religion | 1.2.1 |  | works |  |
| Prepper `io.github.escapedcanadian.prepper` | Inventory | 0.8.3 | x86-64 | works |  |
| ProjectLaogai `org.mosad.seil0.projectlaogai` | Science & Education | 0.6.0 |  | works |  |
| QRieux - QR Scanner `net.hilson.qrieux` | Multimedia | 1.9.2 | x86-64 | works |  |
| Rank-My-Favs `com.dessalines.rankmyfavs` | Writing | 0.6.23 | x86-64 | works |  |
| Readwide `com.readwide.manager` | Ebook Reader | 1.0.22 | ARM64 | works |  |
| RecorderX `com.zygisk_enc.RecorderX` | Recorder | 3.2.2 |  | works |  |
| Remember: Notes & Reminders `dev.bikram.remember.gh` | Note | 1.31.1 | x86-64 | works |  |
| Resticopia `org.dydlakcloud.resticopia` | Cloud Storage & File Sync | 0.8.7 | ARM64 | works |  |
| ReteGet `com.reteget` | App Store & Updater | 0.6.3 |  | works |  |
| RKNHardering `com.notcvnt.rknhardering` | Network Analyzer | 2.11.0 | x86-64 | works |  |
| Robot36 - SSTV Image Decoder `xdsopl.robot36` | Connectivity | 2.18 |  | works |  |
| Ruffle `rs.ruffle` | Emulator | 0.261214 | x86-64 | works |  |
| RWR: onlooker alert `io.github.revocx35.rwr` | Security | 1.6.0 | x86-64 | works |  |
| Scoreboard `com.github.vatbub.scoreboard` | Game Helper | 1.0-264 |  | works |  |
| Screen Off Timer `com.inod.screenofftimer` | Timer | 1.3.9 | x86-64 | works |  |
| Screen Time `com.atharok.screentime` | Digital Wellbeing | 1.4.2 | x86-64 | works |  |
| Scrib `dev.thaulow.scrib` | Text Editor | 0.1.9 | x86-64 | works |  |
| Seca Messages `com.seca.messages` | Phone & SMS | 0.1.0-beta15 | ARM64 | works |  |
| Sentry `me.lucky.sentry` | Security | 1.1.2 |  | works |  |
| ShizuStore `me.timschneeberger.shizustore` | App Store & Updater | 1.5.2 | x86-64 | works |  |
| Shop With Mom `org.jdfossapps.android.shopwithmom` | Shopping List | 0.0.6 |  | works |  |
| Shopping List `com.woefe.shoppinglist` | Shopping List | 0.11.0 |  | works |  |
| Simon Tatham's Puzzles `name.boyle.chris.sgtpuzzles` | Puzzle Game | 2025-09-12-1919-23762278-fdroid | x86-64 | works |  |
| Simpill `com.winston69.simpill` | Medication | 1.3.4 |  | works |  |
| Simple Calculator `hpl.apps.android.math` | Calculator | 1.0.2 | x86-64 | works |  |
| Simple. : Fitness Simplified. `tr.com.basarsubasi.simplefitnessapp` | Health Manager | 1.7.15 | ARM64 | works |  |
| SimpleEmail `org.dystopia.email` | Email | 1.5.4 |  | works |  |
| SimpleReminder `felixwiemuth.simplereminder` | Alarm Clock | 0.9.15 |  | works |  |
| Smart Card Emulator `com.vsmartcard.acardemulator` | Development | 4.0 |  | works |  |
| SMS to URL Forwarder `tech.bogomolov.incomingsmsgateway` | Phone & SMS | 2.4.0 |  | works |  |
| Snow `org.baitmooth.snow` | Icon Pack | 1.4.5 |  | works |  |
| Sound Toggle `com.grmasa.soundtoggle` | Volume | 1.3.6 |  | works |  |
| SoundAura `com.cliffracertech.soundaura` | Ambient Sound | 1.6.4 | x86-64 | works |  |
| SoundPod `com.github.soundpod` | Ambient Sound | 2.0.0 | x86-64 | works |  |
| Stateful Speedometer `com.github.timboode.statefulspeedometer` | Navigation | 0.2.0 |  | works |  |
| SubRead Overlay `space.subread.overlay` | Audiobook | 0.5.0 |  | works |  |
| Sudoku (Privacy Friendly) `org.secuso.privacyfriendlysudoku` | Puzzle Game | 3.2.6 |  | works |  |
| Sun Piano `code.alimiracle.sunpiano` | Music Practice Tool | 1.0 | x86-64 | works |  |
| Swatch .beat clock `eu.mirkodi.swatchbeatclock` | Clock | v1.2.7 |  | works |  |
| Tasks.org: Open-source To-Do Lists & Reminders `org.tasks` | Task | 15.14.2 | x86-64 | works |  |
| Tichu Counter `ch.tichu.counter` | Card Game | 0.6.9 | x86-64 | works |  |
| Tickdroid `com.martinhammer.tickdroid` | Habit Tracker | 1.7.0 | x86-64 | works |  |
| TLgemma `org.woheller69.tlgemma` | Speech Recognizer | 1.3 | x86-64 | works |  |
| Transdroid `org.transdroid.full` | Download | 2.5.29 | x86-64 | works |  |
| treehouses remote `io.treehouses.remote` | Remote Access | 6098 | x86-64 | works |  |
| TreniRT `it.trenirt` | Public Transport | 1.7.4 |  | works |  |
| Tumblr Downloader `io.github.akarimarisa.tumblrdownloader` | Download | 1.0.8 |  | works |  |
| Tuty Fruty Slot for Android `eu.veldsoft.tuty.fruty.slot` | Casual Game | 1.12.1 |  | works |  |
| Unofficial Golem.de Reader `de.eknoes.inofficialgolem` | News | 1.2.10 |  | works |  |
| V2EX `im.fdx.v2ex` | Forum | 2.9.7 |  | works |  |
| Valv `se.arctosoft.vault` | File Encryption & Vault | 2.4.1 | x86-64 | works |  |
| Varengold activeTAN `de.varengold.activeTAN` | Password & 2FA | 1.2.0 |  | works |  |
| Vidya Music: Aersia VIP Player `com.mateusrodcosta.apps.vidyamusic` | Multimedia | 3.0.1-R | x86-64 | works |  |
| VLC `org.videolan.vlc` | Cast | 3.7.2 | x86-64 | works |  |
| Volume Control `com.punksta.apps.volumecontrol` | Volume | 2.6.0 |  | works |  |
| wallabag `fr.gaulupeau.apps.InThePoche` | Bookmark | 2.6.0 | x86-64 | works |  |
| WebGPT `org.webgpt.app` | AI Chat | 6.30 |  | works |  |
| Where `net.af0.where` | Location Tracker & Sharer | 2026.11.29.5 | x86-64 | works |  |
| Why am I here? `dev.cena.whyiamhere` | Digital Wellbeing | 0.3.4 | x86-64 | works |  |
| WorkTimer `com.mcsnowflake.worktimer` | Time Tracker | 1.5 | x86-64 | works |  |
| XrayFA `com.android.xrayfa` | VPN & Proxy | 1.7.4 | x86-64 | works |  |
| Zahlenschatzjagd `io.github.glaside.zahlenschatzjagd` | Educational Game | 2.1.0 | x86-64 | works |  |
| Zazen Meditation Timer `at.priv.graf.zazentimer` | Meditation | 3.2.2 |  | works |  |
| Zham `io.github.haykh.zham` | Clock | 1.2.0 | x86-64 | works |  |
| zinna-IME `io.github.soichi11208.zinna` | Clipboard | 0.1.3 | x86-64 | works |  |
| Öffi Sounds `de.oeffisounds.app` | Podcast | 2.11.2 | x86-64 | works |  |
| 1toX `org.og8.a1tox` | Educational Game | 1.00 |  | look at it | few different screens were seen |
| 2026 Football Fixtures Widget `com.dasp.worldcup2026` | Sports & Health | 0.1.0 |  | look at it | few different screens were seen |
| 2048 Open Fun Game `org.andstatus.game2048` | Puzzle Game | 1.16.4 | x86-64 | look at it | few different screens were seen |
| Alex vs Bus: The Race `com.github.m374lx.alexvsbus` | Action Game | 2025.06.16.0 | x86-64 | look at it | few different screens were seen |
| Ameixa `org.xphnx.ameixa` | Icon Pack | 4.11.1 |  | look at it | few different screens were seen |
| Ansible Sempahore Client `org.gsmlg.semaphore` | Development | 1.0.0 | x86-64 | look at it | few different screens were seen |
| Aurora Store `com.aurora.store` | App Store & Updater | 4.8.4 | x86-64 | look at it | it started itself again while it was used |
| Baseline `io.github.anrinion.baseline` | Diet | 1.0.13 | x86-64 | look at it | few different screens were seen |
| BookStash `com.bookstash.app` | Ebook Reader | 0.8.29 |  | look at it | few different screens were seen |
| Bíblia Livre IPM `br.com.valdenor.biblialivreipm` | Religion | 5.6.2 | x86-64 | look at it | few different screens were seen |
| CastBay `com.weenas.castbay` | Cast | 1.13.1 | ARM64 | look at it | few different screens were seen |
| Conversations `eu.siacs.conversations` | Internet | 2.21.5+free | x86-64 | look at it | few different screens were seen |
| DevSwitch `app.devswitch` | Development | 1.4 | x86-64 | look at it | few different screens were seen |
| Dodge `com.dozingcatsoftware.dodge` | Action Game | 1.5.1 |  | look at it | few different screens were seen |
| Doors of Doom `com.github.msx80.doorsofdoom` | Role-Playing Game | 0.0.11 | ARM64 | look at it | few different screens were seen |
| Dozenal Clock `com.example.dozenalclock` | Clock | v0.92 |  | look at it | few different screens were seen |
| DuressKeyboard `duress.keyboard` | Emergency Action | 7.5 |  | look at it | few different screens were seen |
| EmberSpark `com.emberspark.wallet` | Wallet | 1.1.14 | x86-64 | look at it | few different screens were seen |
| Ensemble `com.collotsspot.ensemble` | Online Media Player | 3.0.5 | x86-64 | look at it | few different screens were seen |
| FediSuite `org.fedisuite.mobile` | Social Network | 1.0.1 | ARM64 | look at it | few different screens were seen |
| Feudal Tactics `de.sesu8642.feudaltactics` | Strategy Game | 1.5.5 | x86-64 | look at it | few different screens were seen |
| Flick行列輸入法 `com.crest247.flickarraykeyboard` | Keyboard & IME | 1.0.3 | x86-64 | look at it | few different screens were seen |
| Flux `com.flux` | Calendar & Agenda | 3.2.5 | x86-64 | look at it | few different screens were seen |
| Freies Radio `de.radiozeit.freiesradio.fdroid` | Podcast | 1.0.4 | x86-64 | look at it | few different screens were seen |
| Fulguris Web Browser `net.slions.fulguris.full.fdroid` | Browser | 2.1.3 |  | look at it | few different screens were seen |
| GifBoard `com.gifboard` | Keyboard & IME | v1.0.4 | x86-64 | look at it | few different screens were seen |
| GitSync `com.viscouspot.gitsync` | Code & Forge | 1.8.66 | x86-64 | look at it | few different screens were seen |
| Go To Sleep `com.kaeruct.gotosleep` | Casual Game | 1.4 |  | look at it | few different screens were seen |
| GoDroid `com.samthegliderpilot.godroid` | Board Game | 1.6.1 | ARM64 | look at it | few different screens were seen |
| Grocy: Self-hosted Grocery Management `xyz.zedler.patrick.grocy` | Diet | 3.8.3 | x86-64 | look at it | it started itself again while it was used |
| GymMane `com.gymmane.app` | Diet | 2.8.0 | x86-64 | look at it | few different screens were seen |
| Het Saldo `dev.maartje.hetsaldo` | Pass Wallet | 1.3.1 | x86-64 | look at it | few different screens were seen |
| KFZ-Kennzeichen `luke.kfz` | Reading | 1.0.4 |  | look at it | few different screens were seen |
| Kinetic Link `net.moonbaseone.kinetic.link` | Note | 0.4.7 | x86-64 | look at it | few different screens were seen |
| Lab+ for Gitlab `dev.labplus.app` | Code & Forge | 1.5.0 | x86-64 | look at it | few different screens were seen |
| Lato `ardash.lato` | Sport Game | 1.1.6 | x86-64 | look at it | few different screens were seen |
| Live Wallpaper for Heroes 3 `com.homm3.livewallpaper` | Theming | 4.0.13 | x86-64 | look at it | few different screens were seen |
| LocReminder `com.zaifears.locreminder` | Alarm Clock | 2.2.1 | x86-64 | look at it | few different screens were seen |
| Lona `io.github.lufte.lona` | Action Game | 1.0.2 |  | look at it | few different screens were seen |
| Lyrics Grabbr `com.illusionman1212.lyricsgrabbr` | Lyrics | 1.1.1 | x86-64 | look at it | few different screens were seen |
| Markdown Editor `com.adeeteya.markdown_editor` | Text Editor | 2.1.0 | x86-64 | look at it | few different screens were seen |
| Markor `net.gsantner.markor` | Note | 2026.10.0 |  | look at it | few different screens were seen |
| Mindustry `io.anuke.mindustry` | Strategy Game | 8-fdroid-160.8 | x86-64 | look at it | closed itself while it was used, without an error |
| MuPDF viewer `com.artifex.mupdf.viewer.app` | Ebook Reader | 1.28.5a | ARM64 | look at it | closed itself while it was used, without an error |
| NetManager `pw.dotto.netmanager.foss` | Network Analyzer | 0.2.4-foss | ARM64 | look at it | few different screens were seen |
| NewPipe `org.schabi.newpipe` | Internet | 0.29.3 | x86-64 | look at it | it says: ניקוי דוח שגיאה ניווט למעלה שיתוף זה לא אמור היה לקרות, עמך הסליחה. Guru Meditation. מה קרה: YouTube סירב לספק נתונים, ו |
| Nexus Command Center `com.limecore.nexus` | Finance Manager | 1.23.1 |  | look at it | few different screens were seen |
| Night Mode Enabler `org.michaelevans.nightmodeenabler` | Theming | 1.0 |  | look at it | few different screens were seen |
| Noir Gym `com.noirgym.app` | Workout | 1.2 |  | look at it | few different screens were seen |
| Oblique Strategies `garden.lina.oblique_strategies` | Card Game | 0.1.1 | x86-64 | look at it | few different screens were seen |
| Onde Guardei? `br.com.valdenor.ondeguardei` | Inventory | 0.5.1 | x86-64 | look at it | few different screens were seen |
| Open Pros & Cons `com.robertmengual.open_pros_cons` | Writing | 1.1.0 |  | look at it | few different screens were seen |
| Open Surge: retro game engine `org.opensurge2d.surgeengine` | Platformer Game | 6.1.3.0-fdroid | ARM64 | look at it | few different screens were seen |
| OpenVine `ch.betzengineering.openvine` | Camera | 1.0 | x86-64 | look at it | few different screens were seen |
| OPNsense Manager `com.dt.opnsense_manager` | Firewall | 1.9.1 | x86-64 | look at it | few different screens were seen |
| Paranoid's Pal - Privacy Lock `com.paranoid.privacylock` | Emergency Action | v1.1.9 |  | look at it | few different screens were seen |
| PinDroid `com.pindroid` | Bookmark | 3.3.2 |  | look at it | few different screens were seen |
| Pixel Wheels `com.agateau.tinywheels.android` | Sport Game | 1.0.1 | x86-64 | look at it | few different screens were seen |
| PPSSPP `org.ppsspp.ppsspp` | Emulator | v2.0 | x86-64 | look at it | few different screens were seen |
| Prochain train `eu.lapotre.prochaintrain` | Public Transport | 1.0 |  | look at it | few different screens were seen |
| Quinb: 4 players reaction game `xyz.deepdaikon.quinb` | Action Game | 1.2.5 | x86-64 | look at it | few different screens were seen |
| Quran Revision Companion `com.wqar.quran_mem_helper` | Reading | 1.8.3 | ARM64 | look at it | few different screens were seen |
| RE:INSTEAD `ru.hugeping.reinstead` | Visual Novel | 0.10 | x86-64 | look at it | few different screens were seen |
| Remindrop `com.shadowuro.remindrop` | Task | 0.1.4 | x86-64 | look at it | few different screens were seen |
| Repertoire `io.github.adithya_jayan.myrepertoirapp.fdroid` | Gallery | 5.4.0 | x86-64 | look at it | few different screens were seen |
| RepForge `com.devasy.repforge` | Workout | 2.2.6 | x86-64 | look at it | few different screens were seen |
| RPNcalc `dev.pesic.rpncalc` | Calculator | 1.3.1 | x86-64 | look at it | few different screens were seen |
| Schulrechner `io.cardijey.schulrechner` | Calculator | 1.15.0 |  | look at it | few different screens were seen |
| Seafile `com.seafile.seadroid2` | Cloud Storage & File Sync | 4.0.17 | x86-64 | look at it | few different screens were seen |
| SideDeck `es.manifold.sidedeck` | Local Media Player | 1.1.5 | x86-64 | look at it | few different screens were seen |
| Siete y media `com.example.siete_media` | Card Game | 1.2.0 | x86-64 | look at it | few different screens were seen |
| Sokoban(g) `dev.obfusk.sokobang` | Puzzle Game | 0.2.5 | ARM64 | look at it | few different screens were seen |
| SSHBorg `com.sshborg` | Remote Access | 1.23.0 | x86-64 | look at it | few different screens were seen |
| SuperFreezZ: App stopper `superfreeze.tool.android` | App Manager | 1.1 |  | look at it | few different screens were seen |
| Tafsiri `com.njerahouse.tafsiri` | Translation & Dictionary | 1.0.24 | x86-64 | look at it | few different screens were seen |
| The Universe Decides `com.hugo.theuniversedecides` | Dice | 2.15.0 | x86-64 | look at it | few different screens were seen |
| TkTon Wallet `com.tkton.wallet` | Wallet | 1.2 | x86-64 | look at it | few different screens were seen |
| Todo Agenda `org.andstatus.todoagenda` | Calendar & Agenda | 4.15.2 |  | look at it | few different screens were seen |
| TPMS Libre `com.asahiconsultants.tpmslibre` | Connectivity | 0.4.3 | x86-64 | look at it | few different screens were seen |
| TU Expense Tracker `com.tu.expense.manager` | Finance Manager | 2.9.1 | x86-64 | look at it | few different screens were seen |
| Tuta Mail `de.tutao.tutanota` | Email | 373.261126.0 | x86-64 | look at it | few different screens were seen |
| unjumble `com.wbpxre150.unjumbleapp` | Word Game | 2.0 |  | look at it | few different screens were seen |
| WaDoku `de.miraisoft.wadoku` | Science & Education | 3.2.0 |  | look at it | few different screens were seen |
| Wattz `dubrowgn.wattz` | Battery | 1.20 |  | look at it | few different screens were seen |
| Whisper Noise `io.gitlab.the_phoenix_project0.whisper_noise` | Ambient Sound | 3.1.0 | x86-64 | look at it | few different screens were seen |
| Wiki-Say-It! `wiki.asaf.wikisayit` | Recorder | 0.2.11 | x86-64 | look at it | few different screens were seen |
| Files `com.documentsui.shortcut` | File Manager | 1.0.8 |  | no screen of its own | it only opens another app: engine.files |
| Gcam Services Provider (Basic) `de.lukaspieper.gcam.services` | System | 1.6.1 |  | no screen of its own | a service, a tile or a keyboard for other apps |
| Stopwatch `com.github.muellerma.stopwatch` | Stopwatch | 1.7 |  | no screen of its own | a service, a tile or a keyboard for other apps |
| DataStopwatch `io.github.datastopwatch` | Connectivity | 1.0 |  | fails the second time | the second time: java.lang.IllegalStateException: Fragment StopwatchFragment{480c9f0} (977fe075-245f-4bcb-be35-36878dbcc8ea)} not attached to a context. |
| Duetto `com.duetto` | Voice & Video Chat | 0.9.22 | ARM64 | opens, then fails | java.lang.IllegalArgumentException: Invalid URL host: "שלום abc 12שלום abcשלום abc 12 12" |
| Flashlight Tiramisu `com.pdb82.flashlighttiramisu` | Flashlight | 2.0 |  | opens, then fails | s2.d: lateinit property torchCallback has not been initialized |
| NextPush `org.unifiedpush.distributor.nextpush` | Push | 2.4.2 | x86-64 | opens, then fails | java.lang.RuntimeException: Can't create handler inside thread Thread[DefaultDispatcher-worker-2,5,main] that has not called Looper.prepare() |
| Vinyl Music Player `com.poupa.vinylmusicplayer` | Local Media Player | 1.11.0 |  | opens, then fails | java.lang.IllegalArgumentException: bound must be positive |
| Warpnet `site.warpnet.warpdroid` | Social Network | 0.8.155 | ARM64 | opens, then fails | signal 4 (fault_addr=0x221d14b6270, pc=0x221d14b6270) has no guest handler |
| DigitalValut Logos `io.github.digitalvalut.logos` | Messaging | 73 |  | does not open | com.google.android.gms.common.GooglePlayServicesMissingManifestValueException: A required meta-data tag in your app's AndroidManifest.xml does not exist.  You m |
| Forkyz Scanner `app.crossword.yourealwaysbe.forkyzscanner` | OCR | 8 | x86-64 | does not open | java.lang.RuntimeException: Field dynamicColors_ for w0.b not found. Known fields are [private boolean w0.b.i, private java.lang.String w0.b.j, private java.lan |
| Palette-Cycle `rak.pixellwp` | Wallpaper | 2.3.2 |  | does not open | exit code 0 |
| Read Later `io.github.sak.read.it.later` | Bookmark | 0.1.104 | ARM64 | does not open | its pictures are empty |
| XRCB `com.xrcbapp` | Radio | 1.7.9 | x86-64 | does not open | java.lang.NullPointerException: Attempt to invoke virtual method 'int java.lang.Integer.intValue()' on a null object reference |
