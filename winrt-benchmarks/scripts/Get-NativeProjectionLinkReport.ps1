#requires -Version 7.2
<#
.SYNOPSIS
Join the demand explanation, projection registrars, consumer IR and final COFF symbols by type.
.DESCRIPTION
Use the same binary and build for all inputs. Supply the text output of llvm-nm
and, optionally, one or more klib dump-ir outputs for the business KLIBs.
A GET_OBJECT is an instruction in a compiled body. It does not count initializer
executions. Missing symbols can also reflect inlining or dead code elimination.
External types without a local registrar have blank observations.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$DemandDirectory,
    [Parameter(Mandatory)][string]$Symbols,
    [string[]]$IrDump = @(),
    [string]$ReportDirectory
)
$ErrorActionPreference = 'Stop'
$implementation = Get-Item -LiteralPath $DemandDirectory
if (!$ReportDirectory) {
    $ReportDirectory = Join-Path $implementation.Parent.Parent.FullName "native-demand-reports/$($implementation.Name)"
}
$summary = Get-Content -LiteralPath "$ReportDirectory/summary.txt"
$actual = Get-Content -LiteralPath "$DemandDirectory/demand-report.txt" -TotalCount $summary.Count
if (!$summary.Count -or ($summary -join "`n") -cne ($actual -join "`n")) {
    throw 'Demand report and implementation disagree. Rebuild both tasks for the same binary.'
}

# Read the names from the producer. A WinMD name alone cannot identify a Kotlin class.
$registrars = [Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal)
foreach ($file in Get-ChildItem -LiteralPath "$DemandDirectory/sources" -Recurse -File -Filter projection-registrar.tsv) {
    foreach ($row in Import-Csv -Delimiter "`t" -LiteralPath $file.FullName) {
        $registrars.Add($row.projectedTypeName, $row)
    }
}
if (!$registrars.Count) { throw 'No local projection registrar found.' }

$linked = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
foreach ($line in [IO.File]::ReadLines((Get-Item -LiteralPath $Symbols).FullName)) {
    if ($line -cmatch '^\s*[0-9A-Fa-f]+\s+\S\s+(kclass:\S+|kfun:\S+\.(?:<init>|\$init_global)#internal)$') {
        [void]$linked.Add($Matches[1])
    }
}
if (!$linked.Count) { throw 'Expected llvm-nm output from an unstripped Kotlin/Native binary.' }

$reads = [Collections.Generic.Dictionary[string,int]]::new([StringComparer]::Ordinal)
foreach ($dump in $IrDump) {
    $path = (Get-Item -LiteralPath $dump).FullName
    if ((Get-Content -LiteralPath $path -TotalCount 1) -cnotlike 'MODULE_FRAGMENT *') {
        throw "Expected klib dump-ir output in $path"
    }
    foreach ($line in [IO.File]::ReadLines($path)) {
        if ($line -cmatch '^\s*GET_OBJECT .+ type=(\S+)') {
            $key = $Matches[1]
            $reads[$key] = 1 + $reads[$key]
        }
    }
}

$types = @(Import-Csv -Delimiter "`t" -LiteralPath "$ReportDirectory/types.tsv")
if ("closure=$($types.Count)" -cnotin $summary) { throw 'Incomplete demand explanation.' }
foreach ($type in $types) {
    $entry = $registrars[$type.type]
    $name = $entry.kotlinClassName
    $metadata = $entry.metadataClassName
    $identity = if ($name) { $name.Insert($name.LastIndexOf('.') + 1, 'WinRTId$') }
    [pscustomobject]@{
        Type = $type.type
        KotlinClass = $name
        Producer = $type.producer
        Direct = $type.direct
        Parent = $type.parent
        Root = $type.root
        RcwPolicy = $type.'rcw-policy'
        Construction = $type.'construction-demand'
        MetadataReads = if ($metadata -and $IrDump.Count) { [int]$reads[$metadata] }
        ClassLinked = if ($name) { $linked.Contains("kclass:$name") }
        MetadataLinked = if ($metadata) { $linked.Contains("kclass:$metadata") }
        IdentityInitializer = if ($identity) { $linked.Contains("kfun:$identity." + '$init_global#internal') }
        InternalConstructor = if ($name) { $linked.Contains("kfun:$name.<init>#internal") }
    }
}
