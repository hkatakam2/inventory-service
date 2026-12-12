#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"

CYAN='\033[0;36m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

header() {
  echo -e "\n${CYAN}=== $1 ===${NC}"
}

pretty_json() {
  python3 -m json.tool 2>/dev/null || cat
}

header "0. Seeding MySQL (WH-BLR-1) via docker compose"
docker compose exec -T mysql mysql -uroot -proot inventory_db -e "
DELETE FROM reservation_items;
DELETE FROM reservations;
DELETE FROM inventory;
INSERT INTO inventory (warehouse_id, item_id, available_qty, reserved_qty) VALUES
  ('WH-BLR-1', 'SKU-PHONE-15', 5, 0),
  ('WH-BLR-1', 'SKU-CASE-BLK', 20, 0),
  ('WH-BLR-1', 'SKU-CHARGER-65W', 10, 0);
SELECT warehouse_id, item_id, available_qty, reserved_qty FROM inventory ORDER BY item_id;
"

header "1. POST /inventory/availability (Batched Cart Check)"
curl -s -X POST "${BASE_URL}/inventory/availability" \
  -H "Content-Type: application/json" \
  -d '{
    "warehouseId": "WH-BLR-1",
    "items": [
      {"itemId": "SKU-PHONE-15", "quantity": 2},
      {"itemId": "SKU-CASE-BLK", "quantity": 3},
      {"itemId": "SKU-MISSING", "quantity": 1}
    ]
  }' | pretty_json

header "2. POST /reservations (201 Created -> HELD)"
CREATE_JSON=$(curl -s -X POST "${BASE_URL}/reservations" \
  -H "Content-Type: application/json" \
  -d '{
    "userId": "user-42",
    "warehouseId": "WH-BLR-1",
    "items": [
      {"itemId": "SKU-PHONE-15", "quantity": 2},
      {"itemId": "SKU-CASE-BLK", "quantity": 3}
    ]
  }')
echo "$CREATE_JSON" | pretty_json
RES_ID=$(echo "$CREATE_JSON" | python3 -c "import sys, json; print(json.load(sys.stdin)['reservationId'])")
echo -e "${GREEN}Created Reservation ID: ${RES_ID}${NC}"

header "MySQL State After Create (HELD)"
docker compose exec -T mysql mysql -uroot -proot inventory_db -e \
  "SELECT warehouse_id, item_id, available_qty, reserved_qty FROM inventory ORDER BY item_id;"

header "3. GET /reservations/${RES_ID}"
curl -s "${BASE_URL}/reservations/${RES_ID}" | pretty_json

header "4. POST /reservations/${RES_ID}/confirm (200 OK -> CONFIRMED)"
curl -s -X POST "${BASE_URL}/reservations/${RES_ID}/confirm" | pretty_json

header "MySQL State After Confirm (CONFIRMED)"
docker compose exec -T mysql mysql -uroot -proot inventory_db -e \
  "SELECT warehouse_id, item_id, available_qty, reserved_qty FROM inventory ORDER BY item_id;"

header "5. POST /reservations/${RES_ID}/confirm Again (409 Conflict)"
curl -s -X POST "${BASE_URL}/reservations/${RES_ID}/confirm" | pretty_json

header "6. POST /reservations Insufficient Stock (409 Conflict + Atomic Rollback)"
curl -s -X POST "${BASE_URL}/reservations" \
  -H "Content-Type: application/json" \
  -d '{
    "userId": "user-99",
    "warehouseId": "WH-BLR-1",
    "items": [
      {"itemId": "SKU-CASE-BLK", "quantity": 2},
      {"itemId": "SKU-PHONE-15", "quantity": 99}
    ]
  }' | pretty_json

header "MySQL State After Failed Reservation (Unchanged)"
docker compose exec -T mysql mysql -uroot -proot inventory_db -e \
  "SELECT warehouse_id, item_id, available_qty, reserved_qty FROM inventory ORDER BY item_id;"

header "7. POST /reservations Empty Cart (400 Bad Request)"
curl -s -X POST "${BASE_URL}/reservations" \
  -H "Content-Type: application/json" \
  -d '{
    "userId": "user-99",
    "warehouseId": "WH-BLR-1",
    "items": []
  }' | pretty_json

echo -e "\n${YELLOW}Demo complete.${NC}"
