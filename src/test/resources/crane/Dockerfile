FROM busybox:1.37

# salvage requires /salvage/volume and /salvage/meta in every crane image, the crane copies the backed up volume to /target
RUN mkdir -p /salvage/volume /salvage/meta /target
COPY crane.sh /crane.sh
ENTRYPOINT ["/bin/sh", "/crane.sh"]
