<?php
declare(strict_types=1);
/** Lecture du dernier relevé et des N lignes récentes. ?token=…&n=50 */
header('Content-Type: application/json; charset=utf-8');

$home = realpath(__DIR__ . '/../../..');
$dir  = $home . '/obd-data';
$token = is_readable($dir . '/.token') ? trim((string) file_get_contents($dir . '/.token')) : '';
$hdr = $_SERVER['HTTP_X_OBD_TOKEN'] ?? ($_GET['token'] ?? '');
if ($token === '' || !hash_equals($token, $hdr)) { http_response_code(403); echo '{"ok":false,"error":"jeton"}'; exit; }

$n = max(1, min(500, (int) ($_GET['n'] ?? 50)));
$days = array_slice(glob($dir . '/obd-*.jsonl') ?: [], -3);
$rows = [];
foreach (array_reverse($days) as $f) {
    $lines = file($f, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES) ?: [];
    foreach (array_reverse($lines) as $l) {
        $rows[] = json_decode($l, true);
        if (count($rows) >= $n) break 2;
    }
}
echo json_encode(['ok' => true, 'count' => count($rows), 'files' => array_map('basename', $days), 'rows' => $rows],
    JSON_UNESCAPED_UNICODE | JSON_PRETTY_PRINT);
