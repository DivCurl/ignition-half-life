def onTagChange(initialChange, newValue, previousValue, event, executionCount):
	# The featured player down: the line trips (Man Down), and how they went down, never by whom
	if initialChange or not newValue.value or (previousValue is not None and previousValue.value):
		return
	cause = system.tag.readBlocking(["[GameHalfLife]DemoPlant/Line/DownCause"])[0].value or "Man down"
	payload = {"id": "manDownToast", "bottom": 112, "title": "MAN DOWN", "text": u"Line tripped: %s" % cause}
	for s in system.perspective.getSessionInfo(projectFilter="HalfLifeShowcase"):
		system.perspective.sendMessage("gameToast", payload, scope="session", sessionId=s.id)
