"""Single release identity used by build, verification and source packaging."""
VERSION = '0.18.0'
VERSION_CODE = 25
APPLICATION_ID = 'app.reader404'
STEM = '404reader-' + VERSION

CHECKS = 'releases/checks-' + VERSION + '-build' + str(VERSION_CODE)

EXPECTED_SIGNER_SHA256 = '4bbe28ebccaeebf18869841ab4c1738254ac730b2aae3ec0f4f55ff323363158'
