# PFile

Vlastní správce souborů pro Android, napsaný od nuly. Bez internetu (oprávnění INTERNET je v manifestu výslovně odebrané) a bez sběru dat.

## Verze 0.1
- dva panely (na výšku nad sebou, na šířku vedle sebe) nebo jeden s přepínáním
- drobečková navigace, historie zpět, tlačítko nahoru, paměť pozice
- řazení (název / velikost / datum / typ, sestupně), skryté soubory
- výběr (dlouhý stisk nebo klepnutí na ikonu), vybrat vše
- kopírování, přesun, schránka s „Vložit sem“, kopie/přesun do druhého panelu
- mazání, přejmenování, nová složka / soubor
- ZIP: zabalení i rozbalení (ochrana proti zip-slip, staré CP852 názvy)
- šifrování souborů heslem (AES-256-CTR + HMAC-SHA256, PBKDF2) → `.pekienc`
- hledání podle názvu nebo masky (`*.jpg`), největší soubory ve složce
- vlastnosti: velikost složek, počty, práva, SHA-256
- náhledy obrázků, videí a ikony APK
- textový editor (do 2 MB, binárky jen pro čtení)
- instalace APK, otevírání a sdílení přes FileProvider
- boční panel: úložiště, SD karty, běžné složky, záložky

## Verze 0.2
- koš (`.pekitrash` na každém úložišti, obnovení na původní místo, po 30 dnech se maže samo)
- procházení ZIP / JAR / APK / TAR / TAR.GZ bez rozbalení, rozbalení vybraných položek, otevření souboru z archivu
- rozbalení `.gz`
- prohlížeč obrázků: zoom prsty a dvojklepem, švihnutí na další, EXIF otočení, sdílení, mazání do koše
- analýza složky: velikost a podíl každé položky

## Verze 0.3
- 7z a RAR (RAR4) – procházení i rozbalení (commons-compress + xz, junrar)
- přetahování: dlouhý stisk a táhnout → do složky, do druhého panelu; z archivu se tím rozbaluje

## Verze 0.4
- hromadné přejmenování: šablona ({name}, {n}, {ext}, {date}), najít/nahradit, náhled, bezpečně i při prohození názvů
- zobrazení v mřížce s většími náhledy

## Verze 0.6
- operace běží ve službě v popředí s průběhem v oznámení (tlačítko „Na pozadí“, zrušení z oznámení)
- kolize jmen: Přepsat / Sloučit / Přeskočit / Ponechat obojí, volba pro všechny
- lokální záznamy pádů a chyb (Nastavení → Záznamy chyb), nic se neodesílá
- filtr v aktuální složce, výběr rozsahu
- výběr souborů pro jiné aplikace (GET_CONTENT / PICK, i víc najednou)
- zástupce složky na plochu
- ZIP a 7z s heslem (čtení), balení do ZIP (i s heslem AES-256), 7z, TAR.GZ, TAR
- porovnání složek v panelech a jednosměrná synchronizace (přebývající do koše)
- nastavení: motiv, startovní složka, návrhy klávesnice v editoru

## Verze 0.7
- přejmenováno na PFile
- rozložení: dvě obrazovky s přejížděním prstem (výchozí), vedle sebe, nad sebou, jeden panel; na šířku vždy vedle sebe
- při přetahování k okraji obrazovky se přepne na druhou obrazovku

## Verze 0.8
- pryč kategorie z bočního menu
- menu ⋮ bez položek, které jsou v bočním menu

## Verze 0.9
- balíček přejmenován na com.pekispace.pfile (nová aplikace – starou PekiFile odinstalovat)
- nová ikona v Y2K stylu (chrom, lesk, jiskra)
- dialog přetažení: Přesunout / Kopírovat jako tlačítka vpravo; mazání: Do koše / Smazat trvale vpravo
- dialogy a vyskakovací menu na 50 % průhledné

## Verze 0.13
- šifrování celých složek (do jednoho `.pekienc`, dešifruje se zpět na složku)
- „Vysypat koš“ přímo v koši (ikona v horní liště)
- modrá lišta aktivního panelu
- nová ikona ve stylu rodiny P (tmavě fialová, nebesky modrá složka, červené P)
- úklid kódu

## Plán
- RAR5, RAR s heslem
- root režim

## Build
`./gradlew assembleDebug`. Bez dalšího nastavení se APK podepíše výchozím debug klíčem.

Oficiální buildy se podepisují klíčem `keystore/pfile.jks`, který je v repu zašifrovaný heslem. Heslo v repu není: GitHub Actions ho berou ze secretu `PFILE_KEYSTORE_PASSWORD`, lokální build ze souboru `keystore/password.txt` (v `.gitignore`). Push do `main` spustí workflow, který APK nahraje do Releases jako `PFile-<verze>.apk`.
