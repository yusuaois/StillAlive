package com.yusuaois.stillalive.core.pluginapi

/** A plugin or script touched data outside its namespace or data scopes. */
class AccessDeniedException(message: String) : SecurityException(message)
