$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
if ($env:JOSM_JAR) { $JOSM = $env:JOSM_JAR } else { $JOSM = 'C:\Users\AoiLemon\AppData\Local\JOSM\app\josm-custom.jar' }
if ($env:JAVA_HOME) { $JavaHome = $env:JAVA_HOME }
elseif (Test-Path (Join-Path $Root 'tools\zulu21.54.109-ca-jdk21.0.13.0.3-win_x64')) { $JavaHome = Join-Path $Root 'tools\zulu21.54.109-ca-jdk21.0.13.0.3-win_x64' }
else { $JavaHome = 'C:\Users\AoiLemon\Desktop\Workplace\josm-blockfill\tools\zulu21.54.109-ca-jdk21.0.13.0.3-win_x64' }
$Javac = Join-Path $JavaHome 'bin\javac.exe'
$Java = Join-Path $JavaHome 'bin\java.exe'
$Jar = Join-Path $JavaHome 'bin\jar.exe'
if (!(Test-Path -LiteralPath $JOSM)) { throw 'JOSM 19555 installation jar was not found.' }
if (!(Test-Path -LiteralPath $Javac)) { throw 'Bundled JDK not found. See docs/BUILD.md.' }
$Classes = Join-Path $Root 'build\classes'
$Tests = Join-Path $Root 'build\test-classes'
$env:BLOCKFILL_CATALOG_FILE = Join-Path $Root 'resources\landuse.tsv'
New-Item -ItemType Directory -Path $Classes, $Tests, (Join-Path $Root 'dist') -Force | Out-Null
Remove-Item -LiteralPath $Classes -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath $Tests -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $Classes, $Tests -Force | Out-Null
$Sources = Get-ChildItem -LiteralPath (Join-Path $Root 'src\org\openstreetmap\josm\plugins\blockfill') -Filter '*.java' -Recurse | ForEach-Object { $_.FullName }
& $Javac -encoding UTF-8 --release 17 -Xlint:all,-serial -Werror -cp $JOSM -d $Classes $Sources
if ($LASTEXITCODE -ne 0) { throw 'Plugin compilation failed.' }
$TestSources = Get-ChildItem -LiteralPath (Join-Path $Root 'test\org\openstreetmap\josm\plugins\blockfill') -Filter '*.java' -Recurse | ForEach-Object { $_.FullName }
& $Javac -encoding UTF-8 --release 17 -Xlint:all,-serial -Werror -cp "$JOSM;$Classes" -d $Tests $TestSources
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
& $Java -cp "$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.BlockGeometryTest
if ($LASTEXITCODE -ne 0) { throw 'Geometry test failed.' }
& $Java -cp "$JOSM;$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.BlockFillModeTest
if ($LASTEXITCODE -ne 0) { throw 'Road filter test failed.' }
& $Java '-Djava.awt.headless=true' -cp "$JOSM;$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.RoadCraftTest
if ($LASTEXITCODE -ne 0) { throw 'RoadCraft topological test failed.' }
Copy-Item (Join-Path $Root 'resources\name-vocabulary.tsv') (Join-Path $Classes 'name-vocabulary.tsv') -Force
Copy-Item (Join-Path $Root 'resources\poi-name-vocabulary.tsv') (Join-Path $Classes 'poi-name-vocabulary.tsv') -Force
Copy-Item (Join-Path $Root 'resources\name-reference-blocklist.txt') (Join-Path $Classes 'name-reference-blocklist.txt') -Force
& $Java -cp "$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.PlaceNameGeneratorTest
if ($LASTEXITCODE -ne 0) { throw 'Name generator test failed.' }
& $Java -ea -cp "$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.PoiNameGeneratorTest
if ($LASTEXITCODE -ne 0) { throw 'POI name generator test failed.' }
& $Java -ea -cp "$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.PoiPlacementGeometryTest
if ($LASTEXITCODE -ne 0) { throw 'POI placement geometry test failed.' }
& $Java -ea '-Djava.awt.headless=true' -cp "$JOSM;$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.BlockPoiPlannerTest
if ($LASTEXITCODE -ne 0) { throw 'Block POI planner integration test failed.' }
& $Java -ea '-Djava.awt.headless=true' -cp "$JOSM;$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.HuaxiaPoiTest
if ($LASTEXITCODE -ne 0) { throw 'Huaxia POI & road test failed.' }
Copy-Item (Join-Path $Root 'resources\landuse.tsv') (Join-Path $Classes 'landuse.tsv') -Force
& $Java "-Dblockfill.catalog=$env:BLOCKFILL_CATALOG_FILE" -cp "$JOSM;$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.CatalogSmokeTest
if ($LASTEXITCODE -ne 0) { throw 'Catalog test failed.' }
& $Java '-Djava.awt.headless=true' -cp "$JOSM;$Classes;$Tests" org.openstreetmap.josm.plugins.blockfill.UiStartupTest
if ($LASTEXITCODE -ne 0) { throw 'UI and naming workflow test failed.' }
$Info = "Manifest-Version: 1.0`n" + (Get-Content -LiteralPath (Join-Path $Root 'plugin.cfg') -Raw -Encoding UTF8).TrimEnd() + "`nMain-Class: org.openstreetmap.josm.plugins.blockfill.BlockFillPlugin`n`n"
$Manifest = Join-Path $Root 'build\MANIFEST.MF'
[IO.File]::WriteAllText($Manifest, $Info, [Text.UTF8Encoding]::new($false))
Copy-Item (Join-Path $Root 'resources\landuse.tsv') (Join-Path $Classes 'landuse.tsv') -Force
Copy-Item (Join-Path $Root 'resources\blockfill.mapcss') (Join-Path $Classes 'blockfill.mapcss') -Force
$Output = Join-Path $Root 'dist\josm-blockfill.jar'
& $Jar --create --file $Output --manifest $Manifest -C $Classes .
if ($LASTEXITCODE -ne 0) { throw 'JAR packaging failed.' }
Write-Host "Built: $Output"
