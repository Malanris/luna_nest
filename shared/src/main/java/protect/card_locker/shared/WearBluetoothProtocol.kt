package protect.card_locker.shared

import java.util.UUID

object WearBluetoothProtocol {
    val BT_SERVICE_UUID: UUID = UUID.fromString("69b16365-5cac-43f1-af2b-db590ba24636")
    const val BT_SERVICE_NAME = "LunaNestWear"
    const val PROTOCOL_VERSION = 1
    const val PROTOCOL_MINOR_VERSION = 1
    const val BT_CMD_VERSIONS = "/VERSIONS"
    const val BT_CMD_TOKEN_PREFIX = "TOKEN:"
    const val BT_CMD_VERSION_PREFIX = "/V$PROTOCOL_VERSION/"
    const val BT_CMD_CARDS_PAGE_PREFIX = "${BT_CMD_VERSION_PREFIX}CARDS_REQUEST_PAGE/"
    const val BT_RESPONSE_NOT_AUTHORIZED = "NOT_AUTHORIZED"
    const val PAGE_SIZE = 10
}
