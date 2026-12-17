-- Rename the geocoding job classes to drop the "Listener" suffix.
-- Quartz persists the job class name in qrtz_job_details, so it must be
-- updated here so that existing scheduled triggers keep working.
UPDATE qrtz_job_details
SET job_class_name = 'com.dedicatedcode.reitti.service.geocoding.BulkReverseGeocodingJob'
WHERE job_class_name = 'com.dedicatedcode.reitti.service.geocoding.BulkReverseGeocodingListener';

UPDATE qrtz_job_details
SET job_class_name = 'com.dedicatedcode.reitti.service.geocoding.ReverseGeocodingJob'
WHERE job_class_name = 'com.dedicatedcode.reitti.service.geocoding.ReverseGeocodingListener';